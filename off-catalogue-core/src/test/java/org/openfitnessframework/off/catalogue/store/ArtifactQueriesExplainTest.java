package org.openfitnessframework.off.catalogue.store;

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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * AC-27: with at least 100,000 stored artifacts, every lookup of the artifact store uses an index
 * and no sequential scan on the artifact tables. Runs the exact SQL of {@link ArtifactQueries}.
 */
public class ArtifactQueriesExplainTest {

  private static final int ARTIFACTS = 100_000;
  private static final String MANY = "https://example.org/many-versions";

  private static TestDatabase postgres;
  private static HikariDataSource pool;

  @BeforeAll
  static void seed() throws IOException, SQLException {
    postgres = new TestDatabase();
    pool = postgres.newDatabase();
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      // A third in PostgreSQL (report, profile, definition), the rest blob types incl. evidence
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
      // One id per artifact except evidence; one id with many versions; some digests under many ids
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT 'https://example.org/artifacts/' || (row_number() OVER ()), digest,"
              + " stored_at FROM artifact WHERE artifact_type <> 'evidence'");
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at)"
              + " SELECT '"
              + MANY
              + "', digest, stored_at FROM artifact"
              + " WHERE artifact_type = 'profile' ORDER BY stored_at LIMIT 2000");
      seedOwnershipAndProvenance(s);
      seedPublishedVersions(s);
      s.execute("ANALYZE artifact");
      s.execute("ANALYZE artifact_id");
    }
  }

  /**
   * PROJ-5 rows: one held id per id (report ids without owner), 1,000 owners, provenance for every
   * digest and every pair. Public so that the ownership EXPLAIN test seeds the same way.
   */
  public static void seedOwnershipAndProvenance(Statement s) throws SQLException {
    s.execute(
        "INSERT INTO held_id (id, artifact_type, owner_sub, created_at)"
            + " SELECT DISTINCT ON (i.id) i.id, a.artifact_type,"
            + " CASE WHEN a.artifact_type = 'report' THEN NULL"
            + " ELSE 'sub-' || (abs(hashtext(i.id)) % 1000) END, i.stored_at"
            + " FROM artifact_id i JOIN artifact a ON a.digest = i.digest"
            + " ORDER BY i.id, i.stored_at");
    s.execute(
        "INSERT INTO artifact_provenance (digest, publisher_sub, publisher_label, recorded_at)"
            + " SELECT digest, 'sub-' || (abs(hashtext(digest)) % 1000), 'Label', stored_at"
            + " FROM artifact");
    s.execute(
        "INSERT INTO artifact_id_provenance (id, digest, publisher_sub, publisher_label,"
            + " recorded_at) SELECT id, digest, 'sub-' || (abs(hashtext(id)) % 1000), NULL,"
            + " stored_at FROM artifact_id");
    s.execute("ANALYZE held_id");
    s.execute("ANALYZE artifact_provenance");
    s.execute("ANALYZE artifact_id_provenance");
  }

  /** PROJ-6 rows: one published version per profile and definition id (except {@link #MANY}). */
  private static void seedPublishedVersions(Statement s) throws SQLException {
    s.execute(
        "INSERT INTO published_version (digest, id, version, artifact_type, name, kind,"
            + " purpose_id)"
            + " SELECT i.digest, i.id, '1.' || (abs(hashtext(i.id)) % 100), a.artifact_type,"
            + " 'Name', CASE WHEN a.artifact_type = 'definition' THEN 'test' END,"
            + " CASE WHEN a.artifact_type = 'profile' THEN 'https://example.org/purpose' END"
            + " FROM artifact_id i JOIN artifact a ON a.digest = i.digest"
            + " WHERE a.artifact_type IN ('profile', 'definition') AND i.id <> '"
            + MANY
            + "'");
    s.execute("ANALYZE published_version");
  }

  private static String someDefinition() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT id, digest FROM published_version WHERE artifact_type = 'definition'"
                    + " ORDER BY digest LIMIT 1")) {
      rs.next();
      return rs.getString(1) + " " + rs.getString(2);
    }
  }

  @AfterAll
  static void stop() throws IOException {
    pool.close();
    postgres.close();
  }

  private static String someDigest() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT digest FROM artifact_id WHERE id = '"
                    + MANY
                    + "' ORDER BY digest LIMIT 1")) {
      rs.next();
      return rs.getString(1);
    }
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

  private static void assertIndexOnly(String plan, String index) {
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
  void byDigestUsesThePrimaryKey() throws SQLException {
    String digest = someDigest();
    assertIndexOnly(plan(ArtifactQueries.FIND_BY_DIGEST, digest), "artifact_pkey");
    assertIndexOnly(plan(ArtifactQueries.CONTENT_BY_DIGEST, digest), "artifact_pkey");
  }

  @Test
  void byIdAndDigestUsesTheIdKey() throws SQLException {
    // Both the primary key (id, digest) and (digest, id) answer it in one index lookup
    assertThat(plan(ArtifactQueries.HELD_UNDER, MANY, someDigest()))
        .doesNotContain("Seq Scan")
        .containsPattern("Index (Only )?Scan using artifact_id_(pkey|by_digest)");
  }

  @Test
  void idsOfADigestUseTheDigestIndex() throws SQLException {
    assertIndexOnly(
        plan(ArtifactQueries.IDS_OF_DIGEST, someDigest(), 101), "artifact_id_by_digest");
  }

  @Test
  void versionsUseTheVersionsIndex() throws SQLException {
    String first = plan(ArtifactQueries.VERSIONS_FIRST, MANY, 101);
    assertIndexOnly(first, "artifact_id_versions");
    assertThat(first)
        .contains("artifact_pkey")
        .contains("artifact_id_provenance_pkey")
        .containsPattern("Index (Only )?Scan using published_version_(pkey|id_version_key)")
        .doesNotContain("Sort");

    String after =
        plan(
            ArtifactQueries.VERSIONS_AFTER,
            MANY,
            OffsetDateTime.of(2026, 1, 1, 1, 0, 0, 0, ZoneOffset.UTC),
            someDigest(),
            101);
    assertIndexOnly(after, "artifact_id_versions");
    assertThat(after)
        .contains("artifact_pkey")
        .contains("artifact_id_provenance_pkey")
        .doesNotContain("Sort");
  }

  @Test
  void ownerAndTypeOfAnIdUseTheHeldIdKey() throws SQLException {
    String id = "https://example.org/artifacts/4242";
    assertIndexOnly(plan(ArtifactQueries.HELD_ID, id), "held_id_pkey");
    assertIndexOnly(plan(ArtifactQueries.HELD_ID_FOR_SHARE, id), "held_id_pkey");
  }

  @Test
  void theLabelOfADigestUsesTheProvenanceKey() throws SQLException {
    assertIndexOnly(
        plan(ArtifactQueries.LABEL_OF_DIGEST, someDigest()), "artifact_provenance_pkey");
  }

  @Test
  void theDigestOfAVersionUsesTheIdVersionKey() throws SQLException {
    String[] definition = someDefinition().split(" ", -1);
    assertIndexOnly(
        plan(ArtifactQueries.DIGEST_OF_VERSION, definition[0], "1.0"),
        "published_version_id_version_key");
  }

  @Test
  void theSummaryOfADigestUsesThePublishedVersionKey() throws SQLException {
    String[] definition = someDefinition().split(" ", -1);
    assertIndexOnly(
        plan(ArtifactQueries.SUMMARY_OF_DIGEST, definition[1]), "published_version_pkey");
  }

  @Test
  void aPinnedDefinitionUsesTheIdAndArtifactKeys() throws SQLException {
    String[] definition = someDefinition().split(" ", -1);
    assertThat(plan(ArtifactQueries.DEFINITION_CONTENT, definition[0], definition[1]))
        .doesNotContain("Seq Scan")
        .containsPattern("Index (Only )?Scan using artifact_id_(pkey|by_digest)")
        .contains("artifact_pkey");
  }
}
