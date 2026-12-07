package org.openfitnessframework.off.catalogue.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.index.IndexBackfill;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * PROJ-8 AC-3: reports and profiles stored before this feature (database at V6) get the same index
 * rows from {@code ofc migrate} as if they had been stored after it.
 */
class IndexMigrationTest {

  private static final String ISSUER = "https://issuer.test/jwks";
  private static final String CHECK = "https://defs.example/check";
  private static final String ASSET = "https://data.example/buildings";

  /** The tables written before V7, in foreign key order. */
  private static final List<String> STORED_TABLES =
      List.of(
          "artifact",
          "artifact_id",
          "held_id",
          "artifact_provenance",
          "artifact_id_provenance",
          "report",
          "issuer_entry",
          "issuer_kid",
          "published_version");

  /** The index tables of this feature. */
  private static final List<String> INDEX_TABLES =
      List.of(
          "report_entry",
          "report_statement",
          "profile_entry",
          "profile_requirement",
          "profile_definition");

  private static io.zonky.test.db.postgres.embedded.EmbeddedPostgres postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  @BeforeAll
  static void start() throws IOException {
    postgres = io.zonky.test.db.postgres.embedded.EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stop() throws IOException {
    postgres.close();
  }

  private static HikariDataSource database(String name) throws SQLException {
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    return Database.pool(
        new DatabaseSettings(
            "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name, "postgres", null));
  }

  private static void atV6(HikariDataSource pool) {
    Flyway.configure().dataSource(pool).locations(Migrations.LOCATION).target("6").load().migrate();
  }

  @Test
  void indexesEarlierReportsAndProfilesWithTheSameRowsAsALiveStore() throws Exception {
    try (HikariDataSource live = database("live");
        HikariDataSource earlier = database("earlier")) {
      Migrations.migrate(live);
      store(live);

      atV6(earlier);
      for (String table : STORED_TABLES) {
        copy(live, earlier, table);
      }
      // V7, V8 (PROJ-12) and V9 (PROJ-15)
      assertThat(Migrations.migrate(earlier)).isEqualTo(3);

      for (String table : INDEX_TABLES) {
        assertThat(rows(earlier, table)).as(table).isNotEmpty().isEqualTo(rows(live, table));
      }
      ReportPage expected = new ReportSearch(live).page(ReportFilter.builder().build(), null, 100);
      assertThat(new ReportSearch(earlier).page(ReportFilter.builder().build(), null, 100))
          .isEqualTo(expected);
      assertThat(expected.items()).hasSize(4);

      // Idempotent: nothing left to index
      assertThat(IndexBackfill.run(earlier)).isEqualTo(new IndexBackfill.Result(0, 0));
      assertThat(Migrations.migrate(earlier)).isZero();
    }
  }

  @Test
  void stopsWithTheDigestOfAStoredReportOffCoreCannotRead() throws SQLException {
    try (HikariDataSource pool = database("broken")) {
      atV6(pool);
      String digest = Sha256.of("not a jws".getBytes(StandardCharsets.UTF_8)).hex();
      try (Connection c = pool.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
                + " content) VALUES ('"
                + digest
                + "', 'report', 'application/vc+jwt', 9, now(), 'database',"
                + " convert_to('not a jws', 'UTF8'))");
        s.execute(
            "INSERT INTO artifact_id (id, digest, stored_at) VALUES ('https://r.test/1', '"
                + digest
                + "', now())");
        s.execute(
            "INSERT INTO report (digest, id, issuer, kid, series, payload_jcs, ingested_at)"
                + " VALUES ('"
                + digest
                + "', 'https://r.test/1', 'https://i.test', 'k', '"
                + "0".repeat(64)
                + "', '"
                + "0".repeat(64)
                + "', now())");
      }
      assertThatThrownBy(() -> Migrations.migrate(pool))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(digest);
    }
  }

  @Test
  void stopsWithTheDigestOfAStoredProfileOffCoreCannotRead() throws SQLException {
    try (HikariDataSource pool = database("brokenprofile")) {
      atV6(pool);
      String digest = Sha256.of("{}".getBytes(StandardCharsets.UTF_8)).hex();
      try (Connection c = pool.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
                + " content) VALUES ('"
                + digest
                + "', 'profile', 'application/json', 2, now(), 'database',"
                + " convert_to('{}', 'UTF8'))");
        s.execute(
            "INSERT INTO artifact_id (id, digest, stored_at) VALUES ('https://p.test/1', '"
                + digest
                + "', now())");
        s.execute(
            "INSERT INTO published_version (digest, id, version, artifact_type, name, purpose_id)"
                + " VALUES ('"
                + digest
                + "', 'https://p.test/1', '1', 'profile', 'P', 'https://purpose.test')");
      }
      assertThatThrownBy(() -> Migrations.migrate(pool))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(digest);
    }
  }

  /** Definitions, two profiles and four reports, one of them an equivocation. */
  private void store(HikariDataSource pool) throws IOException {
    Clock clock = new ReportSearchTest.TickingClock(Instant.parse("2026-11-01T08:00:00.123456Z"));
    ArtifactStore store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
    TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");
    byte[] jwks = TestReports.jwksOf(key);
    IssuerKeys keys =
        new IssuerKeys(
            issuer -> {
              if (!issuer.equals(ISSUER)) {
                throw new FetchException("status 404");
              }
              return jwks;
            },
            clock,
            IssuerKeys.Settings.DEFAULTS);
    ReportIngest ingest = new ReportIngest(store, new ReportRecords(pool), keys, clock);
    DocumentPublication publication = new DocumentPublication(store);
    Publisher publisher = new Publisher("pipeline", "Pipeline");
    String check = definition(CHECK, "1");
    publication.publishDefinition(publisher, bytes(check), null);
    String d = digest(check);
    for (String version : List.of("1", "2")) {
      publication.publishProfile(
          publisher,
          bytes(
              profile(
                  "https://profiles.example/p",
                  version,
                  "https://purposes.example/" + version,
                  List.of(
                      requirement("a", CHECK, d, "{\"v\":" + version + "}"),
                      requirement("b", CHECK, d, "{}")))),
          null);
    }
    List<byte[]> payloads = new ArrayList<>();
    payloads.add(
        payload(
            ISSUER,
            "https://issuer.test/r/1",
            SearchFixtures.Subject.of(ASSET, "s1"),
            List.of(
                record("a", CHECK, d, "{\"v\":1}", "earl:passed"),
                record("b", CHECK, d, "{ \"v\" : 1 }", "earl:failed"),
                record("c", CHECK, d, "{}", "earl:passed"))));
    payloads.add(
        payload(
            ISSUER,
            "https://issuer.test/r/1",
            SearchFixtures.Subject.of(ASSET, "s2"),
            List.of(record("a", CHECK, d, "{\"v\":2}", "earl:passed"))));
    payloads.add(
        payload(
            ISSUER,
            "https://issuer.test/r/2",
            SearchFixtures.Subject.of(ASSET, "s2"),
            List.of(record("a", CHECK, d, "{\"n\":150,\"m\":\"\\u00e9\"}", "earl:failed"))));
    for (byte[] payload : payloads) {
      ingest.ingest(publisher, TestReports.sign(key, payload), null);
    }
    // A manifest digest without validUntil
    String other =
        new String(payloads.get(2), StandardCharsets.UTF_8)
            .replace("\"validUntil\":\"2027-11-02T10:00:00Z\",", "")
            .replace("https://issuer.test/r/2", "https://issuer.test/r/3")
            .replace("\"content\"", "\"manifest\"");
    ingest.ingest(publisher, TestReports.sign(key, bytes(other)), null);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static List<String> rows(HikariDataSource pool, String table) throws SQLException {
    List<String> rows = new ArrayList<>();
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT t::text FROM " + table + " t ORDER BY 1")) {
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
    }
    return rows;
  }

  private static void copy(HikariDataSource from, HikariDataSource to, String table)
      throws SQLException {
    try (Connection source = from.getConnection();
        Connection target = to.getConnection();
        Statement select = source.createStatement();
        ResultSet rs = select.executeQuery("SELECT * FROM " + table)) {
      ResultSetMetaData meta = rs.getMetaData();
      // Only the columns the earlier schema has: later migrations add columns (e.g. V9)
      Set<String> known = new HashSet<>();
      try (Statement probe = target.createStatement();
          ResultSet empty = probe.executeQuery("SELECT * FROM " + table + " LIMIT 0")) {
        ResultSetMetaData targetMeta = empty.getMetaData();
        for (int i = 1; i <= targetMeta.getColumnCount(); i++) {
          known.add(targetMeta.getColumnName(i));
        }
      }
      List<Integer> columns = new ArrayList<>();
      StringBuilder names = new StringBuilder();
      StringBuilder marks = new StringBuilder();
      for (int i = 1; i <= meta.getColumnCount(); i++) {
        if (!known.contains(meta.getColumnName(i))) {
          continue;
        }
        names.append(columns.isEmpty() ? "" : ", ").append(meta.getColumnName(i));
        marks.append(columns.isEmpty() ? "" : ", ").append('?');
        columns.add(i);
      }
      try (PreparedStatement insert =
          target.prepareStatement(
              "INSERT INTO " + table + " (" + names + ") VALUES (" + marks + ")")) {
        while (rs.next()) {
          for (int k = 0; k < columns.size(); k++) {
            int i = columns.get(k);
            insert.setObject(k + 1, rs.getObject(i), meta.getColumnType(i));
          }
          insert.executeUpdate();
        }
      }
    }
  }
}
