package org.openfitnessframework.off.catalogue.ownership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.slf4j.LoggerFactory;

/** AC-23 to AC-26, EC-8 to EC-11: reassignment and pseudonymisation. */
class OwnershipAdminTest {

  private static final UUID FIXED = UUID.fromString("00000000-0000-4000-8000-000000000001");
  private static final Publisher ALICE = new Publisher("alice-sub", "Alice Labs");
  private static final Publisher BOB = new Publisher("bob-sub", "Bob");

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private OwnershipAdmin admin;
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
        new ArtifactStore(
            pool,
            new FileBlobStore(blobs),
            Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC),
            temp);
    admin = new OwnershipAdmin(pool, () -> FIXED);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(OwnershipAdmin.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(OwnershipAdmin.class)).detachAppender(logs);
    pool.close();
  }

  private Sha256 put(Publisher publisher, String type, @Nullable String id, String content)
      throws IOException {
    return store
        .store(
            publisher,
            new StoreRequest(type, "application/json", id, null),
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))
        .digest();
  }

  private @Nullable String owner(String id) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT owner_sub FROM held_id WHERE id = '" + id + "'")) {
      rs.next();
      return rs.getString(1);
    }
  }

  private long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void reassignsOneId() throws Exception {
    put(ALICE, "profile", "urn:x:a", "{\"a\":1}");

    assertThat(admin.reassignId("urn:x:a", "bob-sub")).isEqualTo(1);

    assertThat(owner("urn:x:a")).isEqualTo("bob-sub");
    put(BOB, "profile", "urn:x:a", "{\"a\":2}");
    assertThatThrownBy(() -> put(ALICE, "profile", "urn:x:a", "{\"a\":3}"))
        .isInstanceOf(StoreRejectedException.class);
    assertThat(logs.list)
        .extracting(LogEvents::text)
        .containsExactly("ownership.reassigned id=urn:x:a ids=1 newPublisher=bob-sub");
  }

  @Test
  void reassignsEveryIdOfAPublisherWhateverTheirType() throws Exception {
    put(ALICE, "profile", "urn:x:p", "{\"p\":1}");
    put(ALICE, "definition", "urn:x:d", "{\"d\":1}");
    put(ALICE, "schema", "urn:x:s", "{\"s\":1}");
    put(BOB, "profile", "urn:x:b", "{\"b\":1}");

    assertThat(admin.reassignOwner("alice-sub", "carol-sub")).isEqualTo(3);

    assertThat(owner("urn:x:p")).isEqualTo("carol-sub");
    assertThat(owner("urn:x:d")).isEqualTo("carol-sub");
    assertThat(owner("urn:x:s")).isEqualTo("carol-sub");
    assertThat(owner("urn:x:b")).isEqualTo("bob-sub");
    // The type lock is not affected (EC-11)
    assertThat(count("SELECT count(*) FROM held_id WHERE artifact_type = 'schema'")).isEqualTo(1);
  }

  @Test
  void assignsAnOwnerToAnIdWithoutOne() throws Exception {
    put(ALICE, "profile", "urn:x:legacy", "{\"l\":1}");
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute("UPDATE held_id SET owner_sub = NULL");
    }

    assertThat(admin.reassignId("urn:x:legacy", "alice-sub")).isEqualTo(1);
    put(ALICE, "profile", "urn:x:legacy", "{\"l\":2}");
  }

  @Test
  void reassigningToTheCurrentOwnerChangesNothing() throws Exception {
    put(ALICE, "profile", "urn:x:same", "{\"s\":1}");

    assertThat(admin.reassignId("urn:x:same", "alice-sub")).isZero();
    assertThat(admin.reassignOwner("alice-sub", "alice-sub")).isZero();
    assertThat(admin.reassignOwner("nobody", "alice-sub")).isZero();
    assertThat(owner("urn:x:same")).isEqualTo("alice-sub");
  }

  @Test
  void refusesInvalidReassignments() throws Exception {
    put(ALICE, "profile", "urn:x:r", "{\"r\":1}");
    put(ALICE, "report", "urn:x:report", "{\"report\":1}");

    assertThatThrownBy(() -> admin.reassignId("urn:x:r", ""))
        .isInstanceOf(OwnershipException.class)
        .hasMessageContaining("--to");
    assertThatThrownBy(() -> admin.reassignId("urn:x:r", "erased:123"))
        .isInstanceOf(OwnershipException.class)
        .hasMessageContaining("erased:");
    assertThatThrownBy(() -> admin.reassignId("urn:x:r", "x".repeat(256)))
        .isInstanceOf(OwnershipException.class);
    assertThatThrownBy(() -> admin.reassignId("urn:x:unknown", "bob-sub"))
        .isInstanceOf(OwnershipException.class)
        .hasMessageContaining("does not hold");
    assertThatThrownBy(() -> admin.reassignId("urn:x:report", "bob-sub"))
        .isInstanceOf(OwnershipException.class)
        .hasMessageContaining("Report");
    assertThatThrownBy(() -> admin.reassignOwner("", "bob-sub"))
        .isInstanceOf(OwnershipException.class);
    assertThatThrownBy(() -> admin.reassignOwner("alice-sub", "erased:1"))
        .isInstanceOf(OwnershipException.class);

    assertThat(owner("urn:x:r")).isEqualTo("alice-sub");
    assertThat(owner("urn:x:report")).isNull();
  }

  @Test
  void pseudonymisesEveryOccurrenceAndRemovesTheLabels() throws Exception {
    Sha256 digest = put(ALICE, "profile", "urn:x:p1", "{\"p\":1}");
    put(ALICE, "profile", "urn:x:p1", "{\"p\":2}");
    put(ALICE, "report", "urn:x:rep", "{\"rep\":1}");
    put(BOB, "profile", "urn:x:bob", "{\"p\":1}");

    OwnershipAdmin.Pseudonymised result = admin.pseudonymise("alice-sub");

    String pseudonym = "erased:" + FIXED;
    assertThat(result.pseudonym()).isEqualTo(pseudonym);
    assertThat(result.ids()).isEqualTo(1);
    // 3 digests + 3 pairs by Alice
    assertThat(result.provenance()).isEqualTo(6);
    assertThat(result.records()).isEqualTo(7);
    assertThat(owner("urn:x:p1")).isEqualTo(pseudonym);
    assertThat(
            count(
                "SELECT (SELECT count(*) FROM artifact_provenance WHERE publisher_sub ="
                    + " 'alice-sub') + (SELECT count(*) FROM artifact_id_provenance WHERE"
                    + " publisher_sub = 'alice-sub') + (SELECT count(*) FROM held_id WHERE"
                    + " owner_sub = 'alice-sub')"))
        .isZero();
    assertThat(store.publisherLabel(digest)).isEmpty();
    assertThat(store.versions("urn:x:p1", null, 10).refs())
        .allSatisfy(ref -> assertThat(ref.publisherLabel()).isNull());
    // Bob's records are untouched
    assertThat(store.versions("urn:x:bob", null, 10).refs().get(0).publisherLabel())
        .isEqualTo("Bob");

    // EC-9: the same sub comes back and owns nothing
    assertThatThrownBy(() -> put(ALICE, "profile", "urn:x:p1", "{\"p\":3}"))
        .isInstanceOf(StoreRejectedException.class);
    put(ALICE, "profile", "urn:x:new", "{\"n\":1}");
    assertThat(owner("urn:x:new")).isEqualTo("alice-sub");

    assertThat(logs.list)
        .extracting(LogEvents::text)
        .containsExactly("publisher.pseudonymised pseudonym=" + pseudonym + " ids=1 provenance=6")
        .noneMatch(m -> m.contains("alice-sub"));
  }

  @Test
  void pseudonymisingAnUnknownSubChangesNothing() {
    OwnershipAdmin.Pseudonymised result = admin.pseudonymise("nobody");

    assertThat(result.pseudonym()).isNull();
    assertThat(result.records()).isZero();
    assertThatThrownBy(() -> admin.pseudonymise("")).isInstanceOf(OwnershipException.class);
  }

  @Test
  void aFailingStatementRollsEverythingBack() throws Exception {
    put(ALICE, "profile", "urn:x:tx", "{\"tx\":1}");
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          "CREATE FUNCTION fail() RETURNS trigger LANGUAGE plpgsql AS"
              + " $$ BEGIN RAISE EXCEPTION 'injected'; END $$");
      s.execute(
          "CREATE TRIGGER fail BEFORE UPDATE ON artifact_id_provenance FOR EACH ROW"
              + " EXECUTE FUNCTION fail()");
    }

    assertThatThrownBy(() -> admin.pseudonymise("alice-sub")).isInstanceOf(RuntimeException.class);

    assertThat(owner("urn:x:tx")).isEqualTo("alice-sub");
    assertThat(count("SELECT count(*) FROM artifact_provenance WHERE publisher_sub = 'alice-sub'"))
        .isEqualTo(1);
  }
}
