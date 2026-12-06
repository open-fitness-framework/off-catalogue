package org.openfitnessframework.off.catalogue.ownership;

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
import org.openfitnessframework.off.catalogue.store.ArtifactQueriesExplainTest;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/**
 * AC-28: with at least 100,000 stored artifacts, the lookups of the operator commands (owner of an
 * id, ids owned by a sub, provenance records of a sub) use an index and no sequential scan. Runs
 * the exact SQL of {@link OwnershipQueries}.
 */
class OwnershipQueriesExplainTest {

  private static final int ARTIFACTS = 100_000;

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
              + " SELECT encode(sha256(convert_to(g::text, 'UTF8')), 'hex'),"
              + " (ARRAY['report','profile','definition','method','schema','schema-bundle',"
              + "'codelist','configuration','evidence'])[g % 9 + 1],"
              + " 'application/json', 8,"
              + " timestamptz '2026-01-01 00:00:00+00' + g * interval '1 second',"
              + " CASE WHEN g % 9 < 3 THEN 'database' ELSE 'blob' END,"
              + " CASE WHEN g % 9 < 3 THEN convert_to(lpad(g::text, 8, '0'), 'UTF8') END"
              + " FROM generate_series(1, "
              + ARTIFACTS
              + ") g");
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT 'https://example.org/artifacts/' || (row_number() OVER ()), digest,"
              + " stored_at FROM artifact WHERE artifact_type <> 'evidence'");
      ArtifactQueriesExplainTest.seedOwnershipAndProvenance(s);
      s.execute("ANALYZE artifact");
      s.execute("ANALYZE artifact_id");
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

  private static void assertIndex(String plan, String index) {
    assertThat(plan).doesNotContain("Seq Scan").contains(index);
  }

  @Test
  void holdsAtLeast100000Artifacts() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT count(*) FROM artifact")) {
      rs.next();
      assertThat(rs.getLong(1)).isGreaterThanOrEqualTo(ARTIFACTS);
    }
  }

  @Test
  void ownerOfAnIdUsesTheKey() throws SQLException {
    String id = "https://example.org/artifacts/777";
    assertIndex(plan(OwnershipQueries.HELD_ID_FOR_UPDATE, id), "held_id_pkey");
    assertIndex(plan(OwnershipQueries.REASSIGN_ID, "new-sub", id), "held_id_pkey");
  }

  @Test
  void idsOwnedByASubUseTheOwnerIndex() throws SQLException {
    assertIndex(plan(OwnershipQueries.REASSIGN_OWNER, "new-sub", "sub-17"), "held_id_by_owner");
  }

  @Test
  void provenanceOfASubUsesTheSubIndexes() throws SQLException {
    assertIndex(
        plan(OwnershipQueries.PSEUDONYMISE_PROVENANCE, "erased:x", "sub-17"),
        "artifact_provenance_by_sub");
    assertIndex(
        plan(OwnershipQueries.PSEUDONYMISE_ID_PROVENANCE, "erased:x", "sub-17"),
        "artifact_id_provenance_by_sub");
  }
}
