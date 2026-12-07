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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.index.IndexQueries;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;

/**
 * PROJ-8 AC-20: with 100,000 stored reports with 10 statements each and 1,000 profiles (50
 * requirements each), the plan of every search shape uses indexes and no sequential scan on the
 * report or profile tables. Runs the exact SQL of {@link SearchQueries}; the seeded keys are
 * computed like {@link IndexedStatement}'s, so that the searched values exist.
 */
class SearchQueriesExplainTest {

  private static final int REPORTS = 100_000;
  private static final int PROFILES = 1_000;
  private static final String ISSUER = "https://issuer-417.example/jwks";
  private static final String ASSET = "https://data.example/asset-417";
  private static final String SNAPSHOT = ASSET + "/s/417";
  private static final String DEFINITION = "https://defs.example/d17";
  private static final String PURPOSE = "https://purposes.example/7";

  /** The withdrawal mark of the seeded report {@code r}: a tenth is withdrawn. */
  private static final String WITHDRAWN_REPORT =
      " CASE WHEN r.n % 10 = 3 THEN r.stored_at + interval '1 day' END";

  /** The withdrawal mark of the seeded profile: a tenth is withdrawn. */
  private static final String WITHDRAWN_PROFILE =
      " CASE WHEN n % 10 = 3 THEN stored_at + interval '1 day' END";

  private static TestDatabase postgres;
  private static HikariDataSource pool;

  @BeforeAll
  static void seed() throws IOException, SQLException {
    postgres = new TestDatabase();
    pool = postgres.newDatabase();
    // Seeding takes longer than the pool's socket timeout: a connection of its own, without
    // foreign key triggers during the bulk load
    try (Connection c = DriverManager.getConnection(pool.getJdbcUrl(), "postgres", "");
        Statement s = c.createStatement()) {
      s.execute("SET session_replication_role = replica");
      // The keys of IndexedStatement: SHA-256 of the UTF-8 parts separated by NUL bytes
      s.execute(
          "CREATE FUNCTION k(VARIADIC parts text[]) RETURNS text LANGUAGE sql IMMUTABLE AS $$"
              + " SELECT encode(sha256(string_agg(convert_to(p, 'UTF8'), '\\x00'::bytea"
              + " ORDER BY i)), 'hex') FROM unnest(parts) WITH ORDINALITY AS u(p, i) $$");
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
              + " SELECT 'https://reports.example/' || g, digest, stored_at"
              + " FROM (SELECT row_number() OVER (ORDER BY stored_at) AS g, digest, stored_at"
              + " FROM artifact) a");
      s.execute(
          "CREATE TABLE seed AS SELECT row_number() OVER (ORDER BY i.stored_at) AS n, i.digest,"
              + " i.id, i.stored_at FROM artifact_id i");
      s.execute(
          "INSERT INTO report (digest, id, issuer, kid, series, payload_jcs, ingested_at)"
              + " SELECT digest, id, 'https://issuer-' || (n % 1000) || '.example/jwks', 'k',"
              + " encode(sha256(convert_to(digest, 'UTF8')), 'hex'),"
              + " encode(sha256(convert_to(digest, 'UTF8')), 'hex'), stored_at FROM seed");
      // The 10,000 snapshots of 1,000 assets, with their keys
      s.execute(
          "CREATE TABLE snap AS SELECT m, asset, k(asset) AS asset_key, asset || '/gpkg' AS rep,"
              + " k(asset || '/gpkg') AS rep_key, snapshot, k(snapshot) AS snapshot_key,"
              + " encode(sha256(convert_to(snapshot, 'UTF8')), 'hex') AS subject_digest"
              + " FROM (SELECT m, 'https://data.example/asset-' || (m % 1000) AS asset,"
              + " 'https://data.example/asset-' || (m % 1000) || '/s/' || m AS snapshot"
              + " FROM generate_series(0, 9999) m) x");
      s.execute(
          "INSERT INTO report_entry (digest, stored_at, issuer, asset_id, asset_key,"
              + " representation_id, representation_key, snapshot_id, snapshot_key, digest_kind,"
              + " subject_digest_algorithm, subject_digest, issued_at, valid_from, valid_until,"
              + " assessment_ended_at, statement_count, withdrawn_at)"
              + " SELECT r.digest, r.stored_at, 'https://issuer-' || (r.n % 1000) || '.example/jwks',"
              + " p.asset, p.asset_key, p.rep, p.rep_key, p.snapshot, p.snapshot_key,"
              + " CASE WHEN r.n % 2 = 0 THEN 'content' ELSE 'manifest' END, 'sha-256',"
              + " p.subject_digest, r.stored_at, r.stored_at, NULL, r.stored_at, 10,"
              + WITHDRAWN_REPORT
              + " FROM seed r JOIN snap p ON p.m = r.n % 10000");
      // Ten statements per report out of 200 definitions x 20 parameter values
      s.execute(
          "CREATE TABLE stmt AS SELECT d, q, def, dd, params, k(def, 'sha-256', dd, params) AS sk,"
              + " k(def, 'sha-256', dd) AS rk, k(def) AS dk, k(params) AS pk"
              + " FROM (SELECT d, q, 'https://defs.example/d' || d AS def,"
              + " encode(sha256(convert_to('https://defs.example/d' || d, 'UTF8')), 'hex') AS dd,"
              + " '{\"p\":' || q || '}' AS params"
              + " FROM generate_series(0, 199) d CROSS JOIN generate_series(0, 19) q) x");
      s.execute("CREATE INDEX ON stmt (d, q)");
      s.execute("ANALYZE stmt");
      s.execute(
          "INSERT INTO report_statement (digest, statement_key, ref_key, definition_key,"
              + " parameters_key, stored_at, position, definition_id, definition_algorithm,"
              + " definition_digest, parameters, withdrawn_at)"
              + " SELECT r.digest, t.sk, t.rk, t.dk, t.pk, r.stored_at, j, t.def, 'sha-256', t.dd,"
              + " t.params,"
              + WITHDRAWN_REPORT
              + " FROM seed r CROSS JOIN generate_series(0, 9) j"
              + " JOIN stmt t ON t.d = (r.n + j * 37) % 200 AND t.q = (r.n + j) % 20");
      // 1,000 profiles with 50 requirements each, 50 purposes
      s.execute(
          "CREATE TABLE pseed AS SELECT g AS n,"
              + " encode(sha256(convert_to('profile ' || g, 'UTF8')), 'hex') AS digest,"
              + " 'https://profiles.example/' || g AS id,"
              + " timestamptz '2026-06-01 00:00:00+00' + g * interval '1 second' AS stored_at"
              + " FROM generate_series(1, "
              + PROFILES
              + ") g");
      s.execute(
          "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location,"
              + " content) SELECT digest, 'profile', 'application/json', 2, stored_at, 'database',"
              + " convert_to('{}', 'UTF8') FROM pseed");
      s.execute(
          "INSERT INTO artifact_id (id, digest, stored_at) SELECT id, digest, stored_at FROM pseed");
      s.execute(
          "INSERT INTO published_version (digest, id, version, artifact_type, name, purpose_id)"
              + " SELECT digest, id, '1', 'profile', 'P', 'https://purposes.example/' || (n % 50)"
              + " FROM pseed");
      s.execute(
          "INSERT INTO profile_entry (digest, stored_at, id, version, name, purpose_id,"
              + " purpose_key, withdrawn_at) SELECT digest, stored_at, id, '1', 'P',"
              + " 'https://purposes.example/' || (n % 50), k('https://purposes.example/' || (n % 50)),"
              + WITHDRAWN_PROFILE
              + " FROM pseed");
      s.execute(
          "INSERT INTO profile_requirement (digest, position, requirement_id, statement_key)"
              + " SELECT p.digest, j, 'r' || j, t.sk FROM pseed p CROSS JOIN generate_series(0, 49) j"
              + " JOIN stmt t ON t.d = (p.n + j) % 200 AND t.q = j % 20");
      s.execute(
          "INSERT INTO profile_definition (digest, ref_key, definition_key, stored_at, position,"
              + " definition_id, definition_algorithm, definition_digest, withdrawn_at)"
              + " SELECT p.digest, t.rk, t.dk, p.stored_at, j, t.def, 'sha-256', t.dd,"
              + WITHDRAWN_PROFILE.replace("n %", "p.n %").replace("stored_at", "p.stored_at")
              + " FROM pseed p CROSS JOIN generate_series(0, 49) j"
              + " JOIN stmt t ON t.d = (p.n + j) % 200 AND t.q = 0");
      // PROJ-12: a tenth of the reports and profiles withdrawn, 5,000 tombstones
      s.execute(
          "INSERT INTO artifact_withdrawal (digest, withdrawn_at)"
              + " SELECT digest, stored_at + interval '1 day' FROM seed WHERE n % 10 = 3"
              + " UNION ALL SELECT digest, stored_at + interval '1 day' FROM pseed WHERE n % 10 = 3");
      s.execute(
          "INSERT INTO artifact_tombstone (digest, artifact_type, deleted_at, reason)"
              + " SELECT encode(sha256(convert_to('deleted ' || g, 'UTF8')), 'hex'), 'report',"
              + " timestamptz '2026-07-01 00:00:00+00', 'personal-data'"
              + " FROM generate_series(1, 5000) g");
      for (String table :
          List.of(
              "artifact_withdrawal",
              "artifact_tombstone",
              "artifact",
              "artifact_id",
              "report",
              "report_entry",
              "report_statement",
              "published_version",
              "profile_entry",
              "profile_requirement",
              "profile_definition")) {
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
    return plan(sql.text(), sql.params().toArray());
  }

  private static String plan(String sql, Object... parameters) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement settings = c.createStatement();
        PreparedStatement ps = c.prepareStatement("EXPLAIN (FORMAT TEXT) " + sql)) {
      // What the searches set in their transaction
      settings.execute(SearchQueries.NO_PARALLEL.replace("SET LOCAL", "SET"));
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

  private static void indexed(String plan) {
    assertThat(plan).doesNotContain("Seq Scan").contains("Index");
  }

  private static String hex(String text) {
    return Sha256.of(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hex();
  }

  private static IndexedStatement statement(String definition, String parameters) {
    JsonObject object =
        (JsonObject)
            OffJson.parse(parameters.getBytes(java.nio.charset.StandardCharsets.UTF_8)).value();
    return IndexedStatement.of(
            new ArtifactRef(definition, Digest.sha256(hex(definition)).value()), object)
        .orElseThrow();
  }

  /** The keys of the profile https://profiles.example/417, read like ReportSearch reads them. */
  private static List<String> profileKeys() throws SQLException {
    List<String> keys = new ArrayList<>();
    try (Connection c = pool.getConnection();
        PreparedStatement ps = c.prepareStatement(SearchQueries.PROFILE_REQUIREMENTS)) {
      ps.setString(1, hex("profile 417"));
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          keys.add(rs.getString("statement_key"));
        }
      }
    }
    return keys;
  }

  private static final SearchCursor CURSOR =
      new SearchCursor(Instant.parse("2026-01-01T12:00:00Z"), new Sha256(hex("cursor")));

  @Test
  void holdsTheSeededVolume() throws SQLException {
    assertThat(Long.parseLong(scalar("SELECT count(*) FROM report_entry")))
        .isGreaterThanOrEqualTo(REPORTS);
    assertThat(Long.parseLong(scalar("SELECT count(*) FROM report_statement")))
        .isGreaterThanOrEqualTo(10L * REPORTS);
    assertThat(Long.parseLong(scalar("SELECT count(*) FROM profile_entry")))
        .isGreaterThanOrEqualTo(PROFILES);
    assertThat(profileKeys()).hasSize(50);
    // The seeded keys are IndexedStatement's
    IndexedStatement s = statement(DEFINITION, "{\"p\":17}");
    assertThat(
            scalar(
                "SELECT count(*) FROM report_statement WHERE statement_key = '"
                    + s.statementKey()
                    + "'"))
        .isNotEqualTo("0");
  }

  @Test
  void eachBindingFilterAloneUsesItsIndex() throws SQLException {
    List<ReportFilter> filters =
        List.of(
            ReportFilter.builder().assetId(ASSET).build(),
            ReportFilter.builder().representationId(ASSET + "/gpkg").build(),
            ReportFilter.builder().snapshotId(SNAPSHOT).build(),
            ReportFilter.builder().subjectDigest(null, hex(SNAPSHOT)).build(),
            ReportFilter.builder().subjectDigest("content", hex(SNAPSHOT)).build(),
            ReportFilter.builder().issuer(ISSUER).build());
    for (ReportFilter filter : filters) {
      indexed(plan(SearchQueries.reports(filter, List.of(), null, 101)));
      indexed(plan(SearchQueries.reports(filter, List.of(), CURSOR, 101)));
    }
  }

  @Test
  void aBindingFilterWithAProfileOf50RequirementsUsesIndexes() throws SQLException {
    List<String> keys = profileKeys();
    for (ReportFilter filter :
        List.of(
            ReportFilter.builder().snapshotId(SNAPSHOT).build(),
            ReportFilter.builder().assetId(ASSET).build(),
            ReportFilter.builder().subjectDigest("manifest", hex(SNAPSHOT)).build())) {
      indexed(plan(SearchQueries.reports(filter, keys, null, 101)));
      indexed(plan(SearchQueries.reports(filter, keys, CURSOR, 101)));
    }
    // A profile without binding filter
    indexed(plan(SearchQueries.reports(ReportFilter.builder().build(), keys, null, 101)));
    indexed(plan(SearchQueries.reports(ReportFilter.builder().build(), keys, CURSOR, 101)));
    indexed(plan(SearchQueries.PROFILE_HELD, "https://profiles.example/417", hex("profile 417")));
    indexed(plan(SearchQueries.PROFILE_REQUIREMENTS, hex("profile 417")));
  }

  @Test
  void theDefinitionSearchesUseIndexes() throws SQLException {
    String digest = hex(DEFINITION);
    for (ReportFilter filter :
        List.of(
            ReportFilter.builder().definition(DEFINITION, null, null).build(),
            ReportFilter.builder().definition(DEFINITION, digest, null).build(),
            ReportFilter.builder().definition(DEFINITION, null, "{\"p\":17}").build(),
            ReportFilter.builder().definition(DEFINITION, digest, "{\"p\":17}").build(),
            ReportFilter.builder()
                .snapshotId(SNAPSHOT)
                .definition(DEFINITION, digest, null)
                .build(),
            ReportFilter.builder()
                .issuer(ISSUER)
                .definition(DEFINITION, null, "{\"p\":17}")
                .build())) {
      String first = plan(SearchQueries.reports(filter, List.of(), null, 101));
      indexed(first);
      assertThat(first).doesNotContain("Sort");
      indexed(plan(SearchQueries.reports(filter, List.of(), CURSOR, 101)));
    }
  }

  @Test
  void theStatementSearchWith50StatementsAndABindingFilterUsesIndexes() throws SQLException {
    List<IndexedStatement> statements = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      statements.add(statement("https://defs.example/d" + (i * 3), "{\"p\":" + (i % 20) + "}"));
    }
    List<String> keys = statements.stream().map(IndexedStatement::statementKey).toList();
    ReportFilter filter =
        ReportFilter.builder().snapshotId(SNAPSHOT).statements(statements).build();
    indexed(plan(SearchQueries.reports(filter, keys, null, 101)));
    indexed(plan(SearchQueries.reports(filter, keys, CURSOR, 101)));
    ReportFilter issuer = ReportFilter.builder().issuer(ISSUER).statements(statements).build();
    indexed(plan(SearchQueries.reports(issuer, keys, null, 1001)));
    ReportFilter only = ReportFilter.builder().statements(statements).build();
    indexed(plan(SearchQueries.reports(only, keys, null, 1001)));
    indexed(plan(SearchQueries.reports(only, keys, CURSOR, 1001)));
    ReportFilter withDefinition =
        ReportFilter.builder().statements(statements).definition(DEFINITION, null, null).build();
    indexed(plan(SearchQueries.reports(withDefinition, keys, null, 101)));
  }

  /** PROJ-12 AC-21: every report search shape with {@code withdrawn=include} uses indexes. */
  @Test
  void everyReportSearchShapeIncludingWithdrawnReportsUsesIndexes() throws SQLException {
    List<IndexedStatement> statements = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      statements.add(statement("https://defs.example/d" + (i * 3), "{\"p\":" + (i % 20) + "}"));
    }
    List<String> statementKeys = statements.stream().map(IndexedStatement::statementKey).toList();
    String digest = hex(DEFINITION);
    List<String> none = List.of();
    List<String> profile = profileKeys();
    record Shape(ReportFilter.Builder filter, List<String> keys) {}
    List<Shape> shapes =
        List.of(
            new Shape(ReportFilter.builder(), none),
            new Shape(ReportFilter.builder().assetId(ASSET), none),
            new Shape(ReportFilter.builder().representationId(ASSET + "/gpkg"), none),
            new Shape(ReportFilter.builder().snapshotId(SNAPSHOT), none),
            new Shape(ReportFilter.builder().subjectDigest("content", hex(SNAPSHOT)), none),
            new Shape(ReportFilter.builder().issuer(ISSUER), none),
            new Shape(ReportFilter.builder().snapshotId(SNAPSHOT), profile),
            new Shape(ReportFilter.builder(), profile),
            new Shape(ReportFilter.builder().definition(DEFINITION, digest, null), none),
            new Shape(ReportFilter.builder().definition(DEFINITION, null, "{\"p\":17}"), none),
            new Shape(
                ReportFilter.builder().snapshotId(SNAPSHOT).definition(DEFINITION, digest, null),
                none),
            new Shape(ReportFilter.builder().statements(statements), statementKeys),
            new Shape(
                ReportFilter.builder().snapshotId(SNAPSHOT).statements(statements), statementKeys));
    for (Shape shape : shapes) {
      ReportFilter filter = shape.filter().includeWithdrawn(true).build();
      for (SearchCursor cursor : java.util.Arrays.asList(null, CURSOR)) {
        String plan = plan(SearchQueries.reports(filter, shape.keys(), cursor, 101));
        indexed(plan);
        assertThat(plan).doesNotContain("withdrawn_at IS NULL");
      }
      // The default hides them
      assertThat(
              plan(
                  SearchQueries.reports(
                      shape.filter().includeWithdrawn(false).build(), shape.keys(), null, 101)))
          .contains("withdrawn_at IS NULL");
    }
  }

  /** PROJ-12 AC-21: the profile search with {@code withdrawn=include}, the tombstone lookup. */
  @Test
  void theProfileSearchesIncludingWithdrawnAndTheTombstoneUseIndexes() throws SQLException {
    String digest = hex(DEFINITION);
    for (ProfileFilter filter :
        List.of(
            new ProfileFilter(null, null, null, true),
            new ProfileFilter(PURPOSE, null, null, true),
            new ProfileFilter(null, DEFINITION, digest, true),
            new ProfileFilter(PURPOSE, DEFINITION, null, true))) {
      indexed(plan(SearchQueries.profiles(filter, null, 101)));
      indexed(plan(SearchQueries.profiles(filter, CURSOR, 101)));
    }
    indexed(plan(SearchQueries.TOMBSTONE, hex("deleted 17")));
  }

  @Test
  void theUnfilteredFirstPageAndAPageWithCursorReadTheTimeIndex() throws SQLException {
    for (SearchCursor cursor : java.util.Arrays.asList(null, CURSOR)) {
      String plan =
          plan(SearchQueries.reports(ReportFilter.builder().build(), List.of(), cursor, 1001));
      indexed(plan);
      assertThat(plan).contains("report_entry_recent").doesNotContain("Sort");
    }
  }

  @Test
  void theItemQueriesUseIndexes() throws SQLException {
    String[] digests = new String[100];
    for (int i = 0; i < digests.length; i++) {
      digests[i] = hex(String.valueOf(i * 997 + 1));
    }
    indexed(plan(SearchQueries.REPORT_DETAILS, (Object) digests));
    indexed(plan(SearchQueries.REPORT_STATEMENTS, digests, 100));
    indexed(plan(SearchQueries.REPORT_MATCHES, digests, profileKeys().toArray(String[]::new)));
  }

  @Test
  void theBackfillOfOfcMigrateUsesIndexes() throws SQLException {
    for (String after : List.of("", hex("50000"))) {
      String plan = plan(IndexQueries.NEXT_REPORTS, after, 500);
      indexed(plan);
      assertThat(plan).contains("report_pkey").contains("report_entry_pkey");
      indexed(plan(IndexQueries.NEXT_PROFILES, after, 500));
    }
  }

  @Test
  void theProfileSearchesUseIndexes() throws SQLException {
    String digest = hex(DEFINITION);
    for (ProfileFilter filter :
        List.of(
            new ProfileFilter(null, null, null),
            new ProfileFilter(PURPOSE, null, null),
            new ProfileFilter(null, DEFINITION, null),
            new ProfileFilter(null, DEFINITION, digest),
            new ProfileFilter(PURPOSE, DEFINITION, null),
            new ProfileFilter(PURPOSE, DEFINITION, digest))) {
      indexed(plan(SearchQueries.profiles(filter, null, 101)));
      indexed(plan(SearchQueries.profiles(filter, CURSOR, 101)));
    }
    String[] digests = new String[100];
    for (int i = 0; i < digests.length; i++) {
      digests[i] = hex("profile " + (i * 7 + 1));
    }
    indexed(plan(SearchQueries.PROFILE_DETAILS, (Object) digests));
    indexed(plan(SearchQueries.PROFILE_DEFINITIONS, (Object) digests));
  }
}
