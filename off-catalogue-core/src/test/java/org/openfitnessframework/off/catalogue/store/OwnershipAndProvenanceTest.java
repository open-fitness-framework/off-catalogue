package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException.Reason;
import org.openfitnessframework.off.catalogue.store.StoreResult.Outcome;
import org.slf4j.LoggerFactory;

/** PROJ-5: ownership, type lock and provenance in the store's write path (AC-14 to AC-22). */
class OwnershipAndProvenanceTest {

  private static final String JSON = "application/json";
  private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");
  private static final Publisher ALICE = new Publisher("alice-sub", "Alice Labs");
  private static final Publisher BOB = new Publisher("bob-sub", null);

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private ListAppender<ILoggingEvent> logs;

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
    store =
        new ArtifactStore(pool, new FileBlobStore(blobs), Clock.fixed(NOW, ZoneOffset.UTC), temp);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ArtifactStore.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(ArtifactStore.class)).detachAppender(logs);
    pool.close();
  }

  private StoreResult put(Publisher publisher, String type, @Nullable String id, String content)
      throws IOException {
    return store.store(
        publisher,
        new StoreRequest(type, JSON, id, null),
        new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
  }

  private void assertRefused(
      Publisher publisher, String type, @Nullable String id, String content, Reason reason) {
    assertThatThrownBy(() -> put(publisher, type, id, content))
        .isInstanceOfSatisfying(
            StoreRejectedException.class, e -> assertThat(e.reason()).isEqualTo(reason));
  }

  private long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private @Nullable String owner(String id) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT owner_sub FROM held_id WHERE id = '" + id + "'")) {
      return rs.next() ? rs.getString(1) : "<not held>";
    }
  }

  private long rows() throws SQLException {
    return count(
        "SELECT (SELECT count(*) FROM artifact) + (SELECT count(*) FROM artifact_id)"
            + " + (SELECT count(*) FROM held_id) + (SELECT count(*) FROM artifact_provenance)"
            + " + (SELECT count(*) FROM artifact_id_provenance)");
  }

  @Test
  void theFirstPublisherOwnsANewId() throws Exception {
    put(ALICE, "profile", "https://example.org/p", "{\"v\":1}");

    assertThat(owner("https://example.org/p")).isEqualTo("alice-sub");
    // The owner may add digests
    assertThat(put(ALICE, "profile", "https://example.org/p", "{\"v\":2}").outcome())
        .isEqualTo(Outcome.STORED);
  }

  @Test
  void anotherPublisherIsRefusedAndNothingChanges() throws Exception {
    put(ALICE, "definition", "https://example.org/d", "{\"v\":1}");
    long before = rows();

    // A new digest, an existing digest under the id, and the exact pair already held
    assertRefused(
        BOB,
        "definition",
        "https://example.org/d",
        "{\"v\":2}",
        Reason.ID_OWNED_BY_ANOTHER_PUBLISHER);
    assertRefused(
        BOB,
        "definition",
        "https://example.org/d",
        "{\"v\":1}",
        Reason.ID_OWNED_BY_ANOTHER_PUBLISHER);
    assertThat(rows()).isEqualTo(before);
    assertThat(logs.list)
        .anySatisfy(e ->
            assertThat(e.getFormattedMessage())
                .isEqualTo(
                    "artifact.store_refused reason=ID_OWNED_BY_ANOTHER_PUBLISHER"
                        + " publisher=\"bob-sub\""));
  }

  @Test
  void aRefusedBlobUploadWritesNoBlob() throws Exception {
    put(ALICE, "schema", "https://example.org/s", "{\"schema\":1}");
    long blobsBefore;
    try (Stream<Path> files = Files.walk(blobs)) {
      blobsBefore = files.filter(Files::isRegularFile).count();
    }

    assertRefused(
        BOB,
        "schema",
        "https://example.org/s",
        "{\"schema\":2}",
        Reason.ID_OWNED_BY_ANOTHER_PUBLISHER);

    try (Stream<Path> files = Files.walk(blobs)) {
      assertThat(files.filter(Files::isRegularFile).count()).isEqualTo(blobsBefore);
    }
  }

  @Test
  void subsAreComparedByteForByte() throws Exception {
    Publisher upper = new Publisher("Ålice-sub", null);
    Publisher lower = new Publisher("ålice-sub", null);
    put(upper, "profile", "https://example.org/u", "{\"u\":1}");

    assertRefused(
        lower,
        "profile",
        "https://example.org/u",
        "{\"u\":2}",
        Reason.ID_OWNED_BY_ANOTHER_PUBLISHER);
  }

  @Test
  void parallelFirstStoresHaveExactlyOneOwner() throws Exception {
    int callers = 8;
    String id = "https://example.org/race";
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<StoreResult>> results = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        Publisher publisher = new Publisher("racer-" + i, null);
        String content = "{\"racer\":" + i + "}";
        Callable<StoreResult> task =
            () -> {
              start.await();
              return put(publisher, "profile", id, content);
            };
        results.add(pool.submit(task));
      }
      start.countDown();
      int stored = 0;
      int refused = 0;
      for (Future<StoreResult> result : results) {
        try {
          result.get();
          stored++;
        } catch (ExecutionException e) {
          assertThat(e.getCause())
              .isInstanceOfSatisfying(
                  StoreRejectedException.class,
                  r -> assertThat(r.reason()).isEqualTo(Reason.ID_OWNED_BY_ANOTHER_PUBLISHER));
          refused++;
        }
      }
      assertThat(stored).isEqualTo(1);
      assertThat(refused).isEqualTo(callers - 1);
      assertThat(owner(id)).startsWith("racer-");
      assertThat(count("SELECT count(*) FROM artifact_id WHERE id = '" + id + "'")).isEqualTo(1);
      // Refused stores of new digests leave no rows behind
      assertThat(count("SELECT count(*) FROM artifact")).isEqualTo(1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void reportIdsHaveNoOwnerAndEvidenceNoId() throws Exception {
    put(ALICE, "report", "https://example.org/r", "{\"r\":1}");
    put(BOB, "report", "https://example.org/r", "{\"r\":2}");
    put(BOB, "report", "https://example.org/r", "{\"r\":1}");

    assertThat(owner("https://example.org/r")).isNull();
    assertThat(count("SELECT count(*) FROM artifact_id WHERE id = 'https://example.org/r'"))
        .isEqualTo(2);

    put(BOB, "evidence", null, "evidence bytes");
    assertThat(count("SELECT count(*) FROM held_id")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM artifact_provenance WHERE publisher_sub = 'bob-sub'"))
        .isEqualTo(2);
  }

  @Test
  void anIdKeepsTheTypeOfItsFirstPublication() throws Exception {
    put(ALICE, "profile", "https://example.org/t", "{\"t\":1}");
    put(ALICE, "definition", "https://example.org/other", "{\"t\":2}");
    long before = rows();

    // Even the owner, with new bytes or bytes held under another id
    assertRefused(
        ALICE, "definition", "https://example.org/t", "{\"t\":3}", Reason.CONFLICTING_ID_TYPE);
    assertRefused(
        ALICE, "definition", "https://example.org/t", "{\"t\":2}", Reason.CONFLICTING_ID_TYPE);
    assertRefused(BOB, "report", "https://example.org/t", "{\"t\":4}", Reason.CONFLICTING_ID_TYPE);
    assertThat(rows()).isEqualTo(before);

    put(ALICE, "report", "https://example.org/rep", "{\"t\":5}");
    assertRefused(
        ALICE, "profile", "https://example.org/rep", "{\"t\":6}", Reason.CONFLICTING_ID_TYPE);
  }

  @Test
  void idsHeldBeforeOwnershipCannotBeClaimedByAStore() throws Exception {
    put(ALICE, "profile", "https://example.org/legacy", "{\"l\":1}");
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute("UPDATE held_id SET owner_sub = NULL WHERE id = 'https://example.org/legacy'");
    }

    assertRefused(
        ALICE, "profile", "https://example.org/legacy", "{\"l\":2}", Reason.ID_WITHOUT_OWNER);
    assertRefused(
        BOB, "profile", "https://example.org/legacy", "{\"l\":1}", Reason.ID_WITHOUT_OWNER);
  }

  @Test
  void recordsProvenanceOnlyForWhatIsNew() throws Exception {
    put(ALICE, "profile", "https://example.org/a", "{\"a\":1}");
    assertThat(count("SELECT count(*) FROM artifact_provenance")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM artifact_id_provenance")).isEqualTo(1);

    // Same store again: nothing new, no provenance
    assertThat(put(ALICE, "profile", "https://example.org/a", "{\"a\":1}").outcome())
        .isEqualTo(Outcome.UNCHANGED);
    assertThat(count("SELECT count(*) FROM artifact_provenance")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM artifact_id_provenance")).isEqualTo(1);

    // Same bytes under a new id by Bob: new pair provenance, digest provenance stays Alice's
    put(BOB, "profile", "https://example.org/b", "{\"a\":1}");
    assertThat(count("SELECT count(*) FROM artifact_provenance")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM artifact_id_provenance")).isEqualTo(2);
    assertThat(
            count(
                "SELECT count(*) FROM artifact_id_provenance WHERE id = 'https://example.org/b'"
                    + " AND publisher_sub = 'bob-sub' AND publisher_label IS NULL"
                    + " AND recorded_at = '2026-12-06T12:00:00Z'"))
        .isEqualTo(1);
  }

  @Test
  void readsTheRecordedLabels() throws Exception {
    Sha256 digest = put(ALICE, "profile", "https://example.org/l", "{\"l\":1}").digest();
    put(BOB, "profile", "https://example.org/l2", "{\"l\":1}");
    Sha256 unlabelled = put(BOB, "profile", "https://example.org/l2", "{\"l\":2}").digest();

    assertThat(store.publisherLabel(digest)).hasValue("Alice Labs");
    assertThat(store.publisherLabel(unlabelled)).isEmpty();
    assertThat(store.versions("https://example.org/l", null, 10).refs())
        .singleElement()
        .satisfies(ref -> assertThat(ref.publisherLabel()).isEqualTo("Alice Labs"));
    assertThat(store.versions("https://example.org/l2", null, 10).refs())
        .extracting(ArtifactRef::publisherLabel)
        .containsOnlyNulls();
  }

  @Test
  void aChangedLabelAppliesToNewPublicationsOnly() throws Exception {
    Sha256 first = put(ALICE, "profile", "https://example.org/c", "{\"c\":1}").digest();
    Publisher renamed = new Publisher("alice-sub", "Alice Labs GmbH");
    Sha256 second = put(renamed, "profile", "https://example.org/c", "{\"c\":2}").digest();

    assertThat(store.publisherLabel(first)).hasValue("Alice Labs");
    assertThat(store.publisherLabel(second)).hasValue("Alice Labs GmbH");
  }

  @Test
  void everyStoreEventCarriesThePublisher() throws Exception {
    put(ALICE, "profile", "https://example.org/e", "{\"e\":1}");
    put(ALICE, "profile", "https://example.org/e2", "{\"e\":1}");
    put(new Publisher("we\"ird\\sub", null), "evidence", null, "x");

    assertThat(logs.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .anySatisfy(
            m -> assertThat(m).startsWith("artifact.stored ").endsWith(" publisher=\"alice-sub\""))
        .anySatisfy(m ->
            assertThat(m).startsWith("artifact.id_added ").endsWith(" publisher=\"alice-sub\""))
        .anySatisfy(m -> assertThat(m).endsWith(" publisher=\"we\\\"ird\\\\sub\""))
        .allSatisfy(m -> assertThat(m).contains(" publisher=\""));
  }

  @Test
  void theMigrationGivesExistingIdsATypeButNoOwner() throws Exception {
    // Simulates rows written before V3 by inserting directly, then re-running the backfill query
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
              + " content) VALUES (repeat('a', 64), 'profile', 'application/json', 1, now(),"
              + " 'database', '\\x31')");
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " VALUES ('https://example.org/old', repeat('a', 64), now())");
      String migration =
          new String(
              getClass()
                  .getResourceAsStream("/db/migration/V3__ownership_and_provenance.sql")
                  .readAllBytes(),
              StandardCharsets.UTF_8);
      int start = migration.indexOf("INSERT INTO held_id");
      s.execute(migration.substring(start, migration.indexOf(';', start)));
    }

    assertThat(owner("https://example.org/old")).isNull();
    assertRefused(
        ALICE, "profile", "https://example.org/old", "{\"n\":1}", Reason.ID_WITHOUT_OWNER);
  }
}
