package org.openfitnessframework.off.catalogue.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.measurementDefinition;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.openfitnessframework.off.catalogue.store.Withdrawals;

/** PROJ-15 AC-1 on embedded PostgreSQL: the definitions list, its filters, order and pages. */
class DefinitionSearchTest {

  static final Publisher ALICE = new Publisher("alice", "Alice");

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private FileBlobStore blobStore;
  private DocumentPublication publication;
  private DefinitionSearch search;
  private Withdrawals withdrawals;
  private LegalDeletion deletion;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = new TestDatabase();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    pool = postgres.newDatabase();
    Clock clock = new ReportSearchTest.TickingClock(Instant.parse("2026-12-07T12:00:00Z"));
    blobStore = new FileBlobStore(blobs);
    ArtifactStore store = new ArtifactStore(pool, blobStore, clock, temp);
    publication = new DocumentPublication(store);
    search = new DefinitionSearch(pool);
    withdrawals = new Withdrawals(pool, clock);
    deletion = new LegalDeletion(pool, clock);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private Sha256 publish(String document) {
    return publication
        .publishDefinition(ALICE, document.getBytes(StandardCharsets.UTF_8), null)
        .digest();
  }

  private List<String> ids(DefinitionFilter filter) {
    return search.page(filter, null, 1000).items().stream()
        .map(i -> i.id() + "@" + i.version())
        .toList();
  }

  private static DefinitionFilter all() {
    return new DefinitionFilter(null, null, false);
  }

  @Test
  void anEmptyCatalogueListsNothing() {
    DefinitionPage page = search.page(all(), null, 100);
    assertThat(page.items()).isEmpty();
    assertThat(page.next()).isNull();
  }

  @Test
  void listsByIdInByteOrderThenByStorageTime() {
    publish(definition("https://b.example/check", "2"));
    publish(definition("https://a.example/check", "1"));
    publish(definition("https://b.example/check", "1"));
    publish(measurementDefinition("https://B.example/measure", "1"));
    publish(definition("https://a.example/~x", "1"));
    assertThat(ids(all()))
        .containsExactly(
            "https://B.example/measure@1",
            "https://a.example/check@1",
            "https://a.example/~x@1",
            "https://b.example/check@2",
            "https://b.example/check@1");
    DefinitionItem first = search.page(all(), null, 1).items().get(0);
    assertThat(first.kind()).isEqualTo("measurement");
    assertThat(first.name()).isEqualTo("Measure 1");
    assertThat(first.withdrawnAt()).isNull();
    assertThat(first.storedAt()).isNotNull();
  }

  @Test
  void kindAndPrefixCombineWithAnd() {
    publish(definition("https://a.example/check", "1"));
    publish(measurementDefinition("https://a.example/measure", "1"));
    publish(measurementDefinition("https://b.example/measure", "1"));
    assertThat(ids(new DefinitionFilter("measurement", null, false)))
        .containsExactly("https://a.example/measure@1", "https://b.example/measure@1");
    assertThat(ids(new DefinitionFilter(null, "https://a.", false)))
        .containsExactly("https://a.example/check@1", "https://a.example/measure@1");
    assertThat(ids(new DefinitionFilter("test", "https://a.", false)))
        .containsExactly("https://a.example/check@1");
    assertThat(ids(new DefinitionFilter("test", "https://b.", false))).isEmpty();
    assertThat(ids(new DefinitionFilter(null, "􏿿", false))).isEmpty();
  }

  @Test
  void withdrawnDefinitionsAreLeftOutUnlessIncluded() {
    Sha256 one = publish(definition("https://a.example/check", "1"));
    publish(definition("https://a.example/check", "2"));
    withdrawals.withdraw(ALICE.sub(), one);
    assertThat(ids(all())).containsExactly("https://a.example/check@2");
    List<DefinitionItem> included =
        search.page(new DefinitionFilter(null, null, true), null, 100).items();
    assertThat(included).extracting(DefinitionItem::version).containsExactly("1", "2");
    assertThat(included.get(0).withdrawnAt()).isNotNull();
    assertThat(included.get(1).withdrawnAt()).isNull();
    // reinstated: listed again, without a withdrawal time
    withdrawals.reinstate(ALICE.sub(), one);
    assertThat(ids(all()))
        .containsExactly("https://a.example/check@1", "https://a.example/check@2");
    assertThat(search.page(all(), null, 100).items().get(0).withdrawnAt()).isNull();
  }

  @Test
  void deletedDefinitionsAreGone() {
    Sha256 one = publish(definition("https://a.example/check", "1"));
    deletion.delete(one, DeletionReason.OTHER, blobStore);
    assertThat(ids(new DefinitionFilter(null, null, true))).isEmpty();
  }

  @Test
  void pagesFollowEachOtherWithoutGapsOrRepeats() {
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      publish(definition("https://a.example/check-" + (i % 3), "v" + i));
    }
    expected.addAll(ids(all()));
    List<String> seen = new ArrayList<>();
    @Nullable String cursor = null;
    int pages = 0;
    do {
      DefinitionPage page = search.page(all(), cursor, 2);
      page.items().forEach(i -> seen.add(i.id() + "@" + i.version()));
      cursor = page.next();
      pages++;
    } while (cursor != null);
    assertThat(seen).containsExactlyElementsOf(expected);
    assertThat(pages).isEqualTo(4);
  }

  @Test
  void aCursorOfOtherFiltersOrMalformedIsRefused() {
    publish(definition("https://a.example/check", "1"));
    publish(definition("https://a.example/check", "2"));
    String next = search.page(all(), null, 1).next();
    assertThat(next).isNotNull();
    assertThatThrownBy(() -> search.page(new DefinitionFilter("test", null, false), next, 1))
        .isInstanceOf(InvalidSearchCursorException.class);
    for (String bad : List.of("x", "%%%", "ZDEuMS4", next + "A")) {
      assertThatThrownBy(() -> search.page(all(), bad, 1))
          .isInstanceOf(InvalidSearchCursorException.class);
    }
  }

  @Test
  void theFilterChecksItsValues() {
    assertThatThrownBy(() -> new DefinitionFilter("other", null, false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DefinitionFilter(null, "", false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DefinitionFilter(null, "a\0", false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DefinitionFilter(null, "a".repeat(2049), false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> search.page(all(), null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> search.page(all(), null, 1001))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(DefinitionFilter.isValidKind("test")).isTrue();
  }
}
