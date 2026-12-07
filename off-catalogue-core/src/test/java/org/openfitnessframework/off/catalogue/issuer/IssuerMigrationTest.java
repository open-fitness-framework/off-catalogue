package org.openfitnessframework.off.catalogue.issuer;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;

/**
 * PROJ-9 AC-6: reports stored before this feature (database at V4) get the same directory from the
 * migration as if they had been ingested after it.
 */
class IssuerMigrationTest {

  private static final String A = "https://a.issuer.test/jwks";
  private static final String B = "https://b.issuer.test/jwks";

  /** The tables that hold stored reports, in foreign key order. */
  private static final List<String> REPORT_TABLES =
      List.of(
          "artifact",
          "artifact_id",
          "held_id",
          "artifact_provenance",
          "artifact_id_provenance",
          "report");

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

  @Test
  void fillsTheDirectoryFromEarlierReportsWithTheSameValuesAsTheIngest() throws Exception {
    try (HikariDataSource live = database("live");
        HikariDataSource earlier = database("earlier")) {
      Migrations.migrate(live);
      ingestReports(live);

      // The same reports, stored by a catalogue at V4 (before this feature)
      Flyway.configure()
          .dataSource(earlier)
          .locations(Migrations.LOCATION)
          .target("4")
          .load()
          .migrate();
      for (String table : REPORT_TABLES) {
        copy(live, earlier, table);
      }
      // V5 (this directory), V6 (PROJ-6, published versions), V7 (PROJ-8, search indexes), V8
      // (PROJ-12, withdrawal and deletion) and V9 (PROJ-15, definitions list)
      assertThat(Migrations.migrate(earlier)).isEqualTo(5);

      IssuerPage expected = new IssuerDirectory(live).page(IssuerFilter.all(), null, 1000);
      IssuerPage migrated = new IssuerDirectory(earlier).page(IssuerFilter.all(), null, 1000);
      assertThat(expected.entries()).hasSize(2);
      assertThat(expected.entries().get(0).reportCount()).isEqualTo(2);
      assertThat(expected.entries().get(0).kids()).hasSize(2);
      assertThat(migrated).isEqualTo(expected);
    }
  }

  @Test
  void migratesAnEmptyCatalogue() throws SQLException {
    try (HikariDataSource empty = database("empty")) {
      Migrations.migrate(empty);
      assertThat(new IssuerDirectory(empty).page(IssuerFilter.all(), null, 10).entries()).isEmpty();
    }
  }

  /** Reports of two issuers: two keys, a re-signed report, an equivocation, a shared id. */
  private void ingestReports(HikariDataSource pool) {
    TestClock clock = new TestClock(Instant.parse("2026-11-01T08:00:00.123456Z"));
    TestReports.IssuerKey a1 = TestReports.generate(A + "/keys/1");
    TestReports.IssuerKey a2 = TestReports.generate(A + "/keys/2");
    TestReports.IssuerKey b1 = TestReports.generate(B + "/keys/1");
    Map<String, byte[]> jwks = new ConcurrentHashMap<>();
    jwks.put(A, TestReports.jwksOf(a1, a2));
    jwks.put(B, TestReports.jwksOf(b1));
    IssuerKeys keys =
        new IssuerKeys(
            issuer -> {
              byte[] document = jwks.get(issuer);
              if (document == null) {
                throw new FetchException("status 404");
              }
              return document;
            },
            clock,
            IssuerKeys.Settings.DEFAULTS);
    ReportIngest ingest =
        new ReportIngest(
            new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp),
            new ReportRecords(pool),
            keys,
            clock);
    Publisher publisher = new Publisher("pipeline", "Pipeline");
    byte[] payload = TestReports.payload(A, "https://reports.test/1", 1);
    List<byte[]> reports =
        List.of(
            TestReports.sign(a1, payload),
            TestReports.sign(a1, payload),
            TestReports.sign(a1, TestReports.payload(A, "https://reports.test/1", 2)),
            TestReports.sign(a2, TestReports.payload(A, "https://reports.test/2", 1)),
            TestReports.sign(b1, TestReports.payload(B, "https://reports.test/1", 1)));
    for (byte[] jws : reports) {
      ingest.ingest(publisher, jws, null);
      clock.advance(Duration.ofSeconds(7).plusNanos(1_000));
    }
  }

  private static void copy(HikariDataSource from, HikariDataSource to, String table)
      throws SQLException {
    try (Connection source = from.getConnection();
        Connection target = to.getConnection();
        Statement select = source.createStatement();
        ResultSet rs = select.executeQuery("SELECT * FROM " + table)) {
      ResultSetMetaData meta = rs.getMetaData();
      int columns = meta.getColumnCount();
      StringBuilder names = new StringBuilder();
      StringBuilder marks = new StringBuilder();
      for (int i = 1; i <= columns; i++) {
        names.append(i > 1 ? ", " : "").append(meta.getColumnName(i));
        marks.append(i > 1 ? ", " : "").append('?');
      }
      try (PreparedStatement insert =
          target.prepareStatement(
              "INSERT INTO " + table + " (" + names + ") VALUES (" + marks + ")")) {
        while (rs.next()) {
          for (int i = 1; i <= columns; i++) {
            insert.setObject(i, rs.getObject(i), meta.getColumnType(i));
          }
          insert.executeUpdate();
        }
      }
    }
  }
}
