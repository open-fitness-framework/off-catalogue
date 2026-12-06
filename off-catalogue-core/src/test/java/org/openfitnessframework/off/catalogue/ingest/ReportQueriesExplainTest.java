package org.openfitnessframework.off.catalogue.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/**
 * PROJ-7 AC-19: with at least 100,000 stored reports, every lookup this feature adds uses an index
 * and no sequential scan. Runs the exact SQL of {@link ReportQueries}.
 */
class ReportQueriesExplainTest {

  private static final int REPORTS = 100_000;

  private static TestDatabase postgres;
  private static HikariDataSource pool;

  @BeforeAll
  static void seed() throws IOException, SQLException {
    postgres = new TestDatabase();
    pool = postgres.newDatabase();
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
              + " content)"
              + " SELECT encode(sha256(convert_to(g::text, 'UTF8')), 'hex'), 'report',"
              + " 'application/vc+jwt', 8,"
              + " timestamptz '2026-01-01 00:00:00+00' + g * interval '1 second', 'database',"
              + " convert_to(lpad(g::text, 8, '0'), 'UTF8')"
              + " FROM generate_series(1, "
              + REPORTS
              + ") g");
      // 1,000 issuers, ids shared by up to three variants (some equivocations)
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT 'https://issuer-' || (n % 1000) || '.example/reports/' || (n / 3), digest,"
              + " stored_at FROM (SELECT row_number() OVER (ORDER BY digest) AS n, digest,"
              + " stored_at FROM artifact) a");
      s.execute(
          "INSERT INTO report (digest, id, issuer, kid, series, payload_jcs, ingested_at)"
              + " SELECT i.digest, i.id, 'https://issuer-' || split_part(split_part(i.id, '-', 2),"
              + " '.', 1) || '.example/jwks', 'https://issuer.example/keys/1',"
              + " encode(sha256(convert_to(i.id, 'UTF8')), 'hex'),"
              + " encode(sha256(convert_to(i.digest, 'UTF8')), 'hex'), i.stored_at"
              + " FROM artifact_id i");
      s.execute("ANALYZE artifact");
      s.execute("ANALYZE artifact_id");
      s.execute("ANALYZE report");
    }
  }

  @AfterAll
  static void stop() throws IOException {
    pool.close();
    postgres.close();
  }

  private static String plan(String sql, Object... parameters) throws SQLException {
    try (Connection c = pool.getConnection();
        PreparedStatement ps = c.prepareStatement("EXPLAIN (FORMAT TEXT) " + sql)) {
      for (int i = 0; i < parameters.length; i++) {
        ps.setObject(i + 1, parameters[i]);
      }
      StringBuilder plan = new StringBuilder();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          plan.append(rs.getString(1)).append('\n');
        }
      }
      return plan.toString();
    }
  }

  private static String anySeries() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT series FROM report LIMIT 1")) {
      rs.next();
      return rs.getString(1);
    }
  }

  @Test
  void holdsAtLeast100000Reports() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT count(*) FROM report")) {
      rs.next();
      assertThat(rs.getLong(1)).isGreaterThanOrEqualTo(REPORTS);
    }
  }

  @Test
  void theReportObjectOfADigestUsesTheKeyAndTheVariantsIndex() throws SQLException {
    String plan = plan(ReportQueries.FIND_BY_DIGEST, "0".repeat(64));
    assertThat(plan).doesNotContain("Seq Scan").contains("report_pkey").contains("report_variants");
  }

  @Test
  void theVariantsOfAnIssuerAndIdUseTheVariantsIndex() throws SQLException {
    String series = anySeries();
    assertThat(plan(ReportQueries.OTHER_PAYLOAD, series, "0".repeat(64)))
        .doesNotContain("Seq Scan")
        .contains("report_variants");
    assertThat(plan(ReportQueries.VARIANTS, series, 100))
        .doesNotContain("Seq Scan")
        .doesNotContain("Sort")
        .contains("report_variants");
  }

  @Test
  void theReingestLookupUsesTheArtifactKey() throws SQLException {
    assertThat(
            plan(
                "SELECT digest, artifact_type, media_type, size, stored_at FROM artifact"
                    + " WHERE digest = ?",
                "0".repeat(64)))
        .doesNotContain("Seq Scan")
        .contains("artifact_pkey");
  }
}
