package org.openfitnessframework.off.catalogue.issuer;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/**
 * PROJ-9 AC-13: with at least 100,000 stored reports from at least 1,000 issuers, every lookup this
 * feature adds uses an index and no sequential scan. Runs the exact SQL of {@link IssuerQueries} on
 * a directory filled by the migration's statements from the seeded reports.
 */
class IssuerQueriesExplainTest {

  private static final int REPORTS = 100_000;
  private static final String ISSUER = "https://issuer-417.example/jwks";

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
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT 'https://reports.example/' || (n / 3), digest, stored_at"
              + " FROM (SELECT row_number() OVER (ORDER BY digest) AS n, digest, stored_at"
              + " FROM artifact) a");
      // 1,000 issuers with three keys each
      s.execute(
          "INSERT INTO report (digest, id, issuer, kid, series, payload_jcs, ingested_at)"
              + " SELECT digest, id, issuer, issuer || '/keys/' || (n % 3), "
              + " encode(sha256(convert_to(issuer, 'UTF8') || '\\x00'::bytea || convert_to(id, 'UTF8')), 'hex'),"
              + " encode(sha256(convert_to(digest, 'UTF8')), 'hex'), stored_at"
              + " FROM (SELECT i.digest, i.id, i.stored_at, row_number() OVER (ORDER BY i.digest)"
              + " AS n, 'https://issuer-' || (abs(hashtext(i.digest)) % 1000) || '.example/jwks'"
              + " AS issuer FROM artifact_id i) r");
      // The statements of migration V5
      s.execute(
          "INSERT INTO issuer_entry (issuer, first_report_at, last_report_at, report_count)"
              + " SELECT issuer, min(ingested_at), max(ingested_at), count(DISTINCT id)"
              + " FROM report GROUP BY issuer");
      s.execute(
          "INSERT INTO issuer_kid (issuer, kid_key, kid, first_report_at, last_report_at)"
              + " SELECT issuer, encode(sha256(convert_to(kid, 'UTF8')), 'hex'), kid,"
              + " min(ingested_at), max(ingested_at) FROM report GROUP BY issuer, kid");
      s.execute("ANALYZE artifact");
      s.execute("ANALYZE artifact_id");
      s.execute("ANALYZE report");
      s.execute("ANALYZE issuer_entry");
      s.execute("ANALYZE issuer_kid");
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
        Object parameter = parameters[i];
        if (parameter instanceof String[] array) {
          ps.setArray(i + 1, c.createArrayOf("text", array));
        } else {
          ps.setObject(i + 1, parameter);
        }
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

  private static String scalar(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }

  @Test
  void holdsAtLeast100000ReportsFrom1000Issuers() throws SQLException {
    assertThat(Long.parseLong(scalar("SELECT count(*) FROM report")))
        .isGreaterThanOrEqualTo(REPORTS);
    assertThat(Long.parseLong(scalar("SELECT count(DISTINCT issuer) FROM report")))
        .isGreaterThanOrEqualTo(1000);
    assertThat(Long.parseLong(scalar("SELECT count(*) FROM issuer_entry")))
        .isGreaterThanOrEqualTo(1000);
  }

  @Test
  void aPageByUriUsesTheKeyWithAndWithoutCursor() throws SQLException {
    assertThat(plan(IssuerQueries.PAGE_FIRST, 101))
        .doesNotContain("Seq Scan")
        .doesNotContain("Sort")
        .contains("issuer_entry_pkey");
    assertThat(plan(IssuerQueries.PAGE_AFTER, ISSUER, 101))
        .doesNotContain("Seq Scan")
        .doesNotContain("Sort")
        .contains("issuer_entry_pkey");
  }

  @Test
  void theIssuerAndPrefixFiltersUseTheKey() throws SQLException {
    assertThat(plan(IssuerQueries.EXACT, ISSUER, 101))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
    assertThat(plan(IssuerQueries.EXACT_AFTER, ISSUER, "https://a", 101))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
    for (String prefix : List.of("https://issuer-41", "https://")) {
      String upper = java.util.Objects.requireNonNull(IssuerFilter.upperBound(prefix));
      assertThat(plan(IssuerQueries.RANGE_FIRST, prefix, upper, 101))
          .doesNotContain("Seq Scan")
          .doesNotContain("Sort")
          .contains("issuer_entry_pkey");
      assertThat(plan(IssuerQueries.RANGE_AFTER, ISSUER, upper, 101))
          .doesNotContain("Seq Scan")
          .doesNotContain("Sort")
          .contains("issuer_entry_pkey");
    }
    assertThat(plan(IssuerQueries.FROM_FIRST, "􏿿", 101))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
  }

  @Test
  void theKidsOfAPageUseTheRecentKeysIndex() throws SQLException {
    String[] page = {ISSUER, "https://issuer-418.example/jwks", "https://issuer-419.example/jwks"};
    assertThat(plan(IssuerQueries.KIDS_OF, page, 101))
        .doesNotContain("Seq Scan on issuer_kid")
        .containsAnyOf("issuer_kid_recent", "issuer_kid_pkey");
    String[] thousand = new String[1000];
    for (int i = 0; i < thousand.length; i++) {
      thousand[i] = "https://issuer-" + i + ".example/jwks";
    }
    assertThat(plan(IssuerQueries.KIDS_OF, thousand, 101))
        .doesNotContain("Seq Scan on issuer_kid")
        .containsAnyOf("issuer_kid_recent", "issuer_kid_pkey");
  }

  @Test
  void theUpdateAtIngestUsesIndexes() throws SQLException {
    String series = scalar("SELECT series FROM report LIMIT 1");
    assertThat(plan(IssuerQueries.ID_IS_NEW, series, "0".repeat(64)))
        .doesNotContain("Seq Scan")
        .contains("report_variants");
    OffsetDateTime at = OffsetDateTime.of(2026, 12, 6, 12, 0, 0, 0, ZoneOffset.UTC);
    assertThat(plan(IssuerQueries.UPSERT_ENTRY, ISSUER, at, at, 1L))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
    assertThat(plan(IssuerQueries.UPSERT_KID, ISSUER, "0".repeat(64), ISSUER + "/keys/9", at, at))
        .doesNotContain("Seq Scan")
        .contains("issuer_kid_pkey");
  }

  /** PROJ-12 AC-21: the recalculation of an issuer after a legal deletion uses indexes. */
  @Test
  void theRecalculationAfterADeletionUsesIndexes() throws SQLException {
    String series = scalar("SELECT series FROM report LIMIT 1");
    String kid = ISSUER + "/keys/1";
    String kidKey = "0".repeat(64);
    OffsetDateTime at = OffsetDateTime.of(2026, 12, 7, 12, 0, 0, 0, ZoneOffset.UTC);
    assertThat(plan(IssuerQueries.SERIES_IS_EMPTY, series))
        .doesNotContain("Seq Scan")
        .contains("Index");
    assertThat(plan(IssuerQueries.ISSUER_TIMES, ISSUER))
        .doesNotContain("Seq Scan")
        .contains("report_issuer_time");
    assertThat(plan(IssuerQueries.KID_TIMES, ISSUER, kid, kid))
        .doesNotContain("Seq Scan")
        .contains("report_issuer_kid_time");
    assertThat(plan(IssuerQueries.UPDATE_ENTRY, at, at, 1L, ISSUER))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
    assertThat(plan(IssuerQueries.DELETE_ENTRY, ISSUER))
        .doesNotContain("Seq Scan")
        .contains("issuer_entry_pkey");
    assertThat(plan(IssuerQueries.UPDATE_KID, at, at, ISSUER, kidKey))
        .doesNotContain("Seq Scan")
        .contains("issuer_kid_pkey");
    assertThat(plan(IssuerQueries.DELETE_KID, ISSUER, kidKey))
        .doesNotContain("Seq Scan")
        .contains("issuer_kid_pkey");
    assertThat(plan(IssuerQueries.DELETE_KIDS, ISSUER))
        .doesNotContain("Seq Scan")
        .containsAnyOf("issuer_kid_pkey", "issuer_kid_recent");
  }
}
