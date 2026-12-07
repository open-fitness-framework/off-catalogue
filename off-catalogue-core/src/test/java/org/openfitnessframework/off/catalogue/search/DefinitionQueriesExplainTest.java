package org.openfitnessframework.off.catalogue.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/**
 * PROJ-15 AC-2: with 100,000 stored artifacts (60,000 reports, 20,000 profiles and 20,000
 * definitions, a tenth of them withdrawn), the plan of every shape of {@code GET /v1/definitions}
 * (each filter, with and without cursor) uses an index and no sequential scan. Runs the exact SQL
 * of {@link DefinitionQueries}.
 */
class DefinitionQueriesExplainTest {

  private static final int REPORTS = 60_000;
  private static final int PROFILES = 20_000;
  private static final int DEFINITIONS = 20_000;

  private static TestDatabase postgres;
  private static HikariDataSource pool;

  @BeforeAll
  static void seed() throws IOException, SQLException {
    postgres = new TestDatabase();
    pool = postgres.newDatabase();
    try (Connection c = DriverManager.getConnection(pool.getJdbcUrl(), "postgres", "");
        Statement s = c.createStatement()) {
      s.execute("SET session_replication_role = replica");
      s.execute(
          "CREATE TABLE seed AS SELECT g AS n,"
              + " encode(sha256(convert_to('artifact ' || g, 'UTF8')), 'hex') AS digest,"
              + " CASE WHEN g <= "
              + REPORTS
              + " THEN 'report' WHEN g <= "
              + (REPORTS + PROFILES)
              + " THEN 'profile' ELSE 'definition' END AS type,"
              + " timestamptz '2026-01-01 00:00:00+00' + g * interval '1 second' AS stored_at"
              + " FROM generate_series(1, "
              + (REPORTS + PROFILES + DEFINITIONS)
              + ") g");
      s.execute(
          "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
              + " content)"
              + " SELECT digest, type, 'application/json', 2, stored_at, 'database',"
              + " convert_to('{}', 'UTF8') FROM seed");
      // Ids: reports one each; profiles and definitions three versions per id
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT CASE type WHEN 'report' THEN 'https://reports.example/' || n"
              + " WHEN 'profile' THEN 'https://profiles.example/' || (n / 3)"
              + " ELSE 'https://defs.example/' || (n % 997) || '/' || (n / 3) END,"
              + " digest, stored_at FROM seed");
      s.execute(
          "INSERT INTO published_version (digest, id, version, artifact_type, name, kind,"
              + " purpose_id)"
              + " SELECT i.digest, i.id, s.n::text, s.type, 'Name ' || s.n,"
              + " CASE WHEN s.type = 'definition' THEN"
              + " CASE WHEN s.n % 2 = 0 THEN 'test' ELSE 'measurement' END END,"
              + " CASE WHEN s.type = 'profile' THEN 'https://purposes.example/1' END"
              + " FROM seed s JOIN artifact_id i ON i.digest = s.digest"
              + " WHERE s.type <> 'report'");
      s.execute(
          "INSERT INTO artifact_withdrawal (digest, withdrawn_at)"
              + " SELECT digest, stored_at + interval '1 day' FROM seed"
              + " WHERE type <> 'report' AND n % 10 = 3");
      s.execute(
          "UPDATE published_version v SET withdrawn_at = w.withdrawn_at"
              + " FROM artifact_withdrawal w WHERE w.digest = v.digest");
      s.execute("DROP TABLE seed");
      for (String table :
          List.of("artifact", "artifact_id", "published_version", "artifact_withdrawal")) {
        s.execute("ANALYZE " + table);
      }
    }
  }

  @AfterAll
  static void stop() throws IOException {
    pool.close();
    postgres.close();
  }

  private static String plan(SearchQueries.Sql sql) throws SQLException {
    try (Connection c = pool.getConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute(SearchQueries.NO_PARALLEL);
      }
      try (PreparedStatement ps = c.prepareStatement("EXPLAIN (FORMAT TEXT) " + sql.text())) {
        List<Object> params = sql.params();
        for (int i = 0; i < params.size(); i++) {
          ps.setObject(i + 1, params.get(i));
        }
        StringBuilder plan = new StringBuilder();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            plan.append(rs.getString(1)).append('\n');
          }
        }
        return plan.toString();
      } finally {
        c.rollback();
      }
    }
  }

  private static long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void holdsAtLeast100000Artifacts() throws SQLException {
    assertThat(count("SELECT count(*) FROM artifact")).isGreaterThanOrEqualTo(100_000);
    assertThat(count("SELECT count(*) FROM published_version WHERE artifact_type = 'definition'"))
        .isEqualTo(DEFINITIONS);
  }

  @Test
  void everyShapeUsesAnIndexAndNoSequentialScan() throws SQLException {
    DefinitionCursor after =
        new DefinitionCursor(
            "https://defs.example/417/30000",
            Instant.parse("2026-01-01T12:00:00Z"),
            Sha256.of(new byte[] {1}));
    List<DefinitionFilter> filters = new ArrayList<>();
    for (@Nullable String kind : new String[] {null, "test", "measurement"}) {
      for (@Nullable String prefix :
          new String[] {null, "https://defs.example/41", "https://", "􏿿"}) {
        filters.add(new DefinitionFilter(kind, prefix, false));
        filters.add(new DefinitionFilter(kind, prefix, true));
      }
    }
    for (DefinitionFilter filter : filters) {
      for (@Nullable DefinitionCursor cursor : new DefinitionCursor[] {null, after}) {
        String plan = plan(DefinitionQueries.page(filter, cursor, 101));
        assertThat(plan)
            .as("plan of %s, cursor %s", filter, cursor)
            .doesNotContain("Seq Scan")
            .containsAnyOf("published_version_definition", "published_version_definition_kind");
      }
    }
  }
}
