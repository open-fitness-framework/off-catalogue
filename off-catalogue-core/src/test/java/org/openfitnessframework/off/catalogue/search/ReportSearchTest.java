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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.ReportRefusedException;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;

/**
 * PROJ-8 AC-1, AC-2, AC-4 to AC-11, AC-13, AC-14, AC-16 to AC-18 and EC-1 to EC-8 on embedded
 * PostgreSQL, with reports ingested through PROJ-7 and profiles published through PROJ-6.
 */
class ReportSearchTest {

  static final Publisher PUBLISHER = new Publisher("pipeline", "Pipeline");
  static final String ISSUER_A = "https://issuer-a.test/jwks";
  static final String ISSUER_B = "https://issuer-b.test/jwks";
  static final String ASSET = "https://data.example/buildings";
  static final String CHECK = "https://defs.example/check";
  static final String OTHER = "https://defs.example/other";
  static final String PURPOSE = "https://purposes.example/planning";
  static final String PROFILE = "https://profiles.example/planning";

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ReportIngest ingest;
  private DocumentPublication publication;
  private ReportSearch search;
  private ProfileSearch profiles;
  private final Map<String, byte[]> jwks = new ConcurrentHashMap<>();
  private final TestReports.IssuerKey keyA = TestReports.generate("https://issuer-a.test/keys/1");
  private final TestReports.IssuerKey keyB = TestReports.generate("https://issuer-b.test/keys/1");

  private String check1;
  private String check1Digest;
  private String check2Digest;
  private String otherDigest;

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
    Clock clock = new TickingClock(Instant.parse("2026-12-06T12:00:00Z"));
    ArtifactStore store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
    IssuerKeys keys = new IssuerKeys(this::fetch, Clock.systemUTC(), IssuerKeys.Settings.DEFAULTS);
    ingest = new ReportIngest(store, new ReportRecords(pool), keys, clock);
    publication = new DocumentPublication(store);
    search = new ReportSearch(pool);
    profiles = new ProfileSearch(pool);
    jwks.put(ISSUER_A, TestReports.jwksOf(keyA));
    jwks.put(ISSUER_B, TestReports.jwksOf(keyB));
    check1 = definition(CHECK, "1");
    check1Digest = digest(check1);
    String check2 = definition(CHECK, "2");
    check2Digest = digest(check2);
    String other = definition(OTHER, "1");
    otherDigest = digest(other);
    for (String document : List.of(check1, check2, other)) {
      publication.publishDefinition(PUBLISHER, bytes(document), null);
    }
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private byte[] fetch(String issuer) throws FetchException {
    byte[] answer = jwks.get(issuer);
    if (answer == null) {
      throw new FetchException("status 404");
    }
    return answer;
  }

  static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /** A clock that moves one second on every read, so that every store has its own time. */
  static final class TickingClock extends Clock {
    private Instant now;

    TickingClock(Instant start) {
      this.now = start;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public synchronized Instant instant() {
      now = now.plusSeconds(1);
      return now;
    }
  }

  private Sha256 report(
      String issuer, String id, SearchFixtures.Subject subject, String... records) {
    TestReports.IssuerKey key = issuer.equals(ISSUER_A) ? keyA : keyB;
    byte[] jws = TestReports.sign(key, payload(issuer, id, subject, List.of(records)));
    return ingest.ingest(PUBLISHER, jws, null).artifact().digest();
  }

  private String passed(String id, String definitionDigest, String parameters) {
    return record(id, CHECK, definitionDigest, parameters, "earl:passed");
  }

  private Sha256 publishProfile(String version, String... requirements) {
    String document = profile(PROFILE, version, PURPOSE, List.of(requirements));
    return publication.publishProfile(PUBLISHER, bytes(document), null).digest();
  }

  private static List<Sha256> digests(ReportPage page) {
    return page.items().stream().map(ReportItem::digest).toList();
  }

  private ReportPage all(ReportFilter filter) {
    return search.page(filter, null, 1000);
  }

  private static IndexedStatement statement(String id, String digest, String parameters) {
    JsonObject object = (JsonObject) OffJson.parse(bytes(parameters)).value();
    return IndexedStatement.of(new ArtifactRef(id, Digest.sha256(digest).value()), object)
        .orElseThrow();
  }

  private long count(String table) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT count(*) FROM " + table)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void indexesAReportInItsIngestTransactionAndNothingForRefusalsOrReIngests() throws Exception {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    byte[] jws =
        TestReports.sign(
            keyA,
            payload(
                ISSUER_A,
                "https://issuer-a.test/reports/1",
                s1,
                List.of(
                    passed("a", check1Digest, "{\"x\":1}"),
                    passed("b", check1Digest, "{\"x\":1}"),
                    passed("c", check1Digest, "{\"x\":2}"))));
    ingest.ingest(PUBLISHER, jws, null);
    assertThat(count("report_entry")).isEqualTo(1);
    // EC-1: two records with one statement are one row
    assertThat(count("report_statement")).isEqualTo(2);

    // An identical re-ingest changes nothing
    ingest.ingest(PUBLISHER, jws, null);
    assertThat(count("report_entry")).isEqualTo(1);
    assertThat(count("report_statement")).isEqualTo(2);

    // A refused ingest (unknown issuer key) indexes nothing
    byte[] refused =
        TestReports.sign(
            TestReports.generate("https://issuer-a.test/keys/1"),
            payload(
                ISSUER_A,
                "https://issuer-a.test/reports/2",
                s1,
                List.of(passed("a", check1Digest, "{}"))));
    assertThatThrownBy(() -> ingest.ingest(PUBLISHER, refused, null))
        .isInstanceOf(ReportRefusedException.class);
    assertThat(count("report_entry")).isEqualTo(1);
    assertThat(count("report_statement")).isEqualTo(2);
  }

  @Test
  void findsReportsBySnapshotBindingIncludingNegativeOnes() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    SearchFixtures.Subject s2 = SearchFixtures.Subject.of(ASSET, "s2");
    SearchFixtures.Subject manifest =
        new SearchFixtures.Subject(
            "https://data.example/other",
            "https://data.example/other/csv",
            "https://data.example/other/snapshots/1",
            "manifest",
            s1.digest());
    Sha256 positive =
        report(ISSUER_A, "https://issuer-a.test/r/1", s1, passed("a", check1Digest, "{}"));
    Sha256 negative =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/2",
            s1,
            record("a", CHECK, check1Digest, "{}", "earl:failed"),
            record("b", OTHER, otherDigest, "{}", "earl:failed"));
    Sha256 second =
        report(ISSUER_B, "https://issuer-b.test/r/1", s2, passed("a", check1Digest, "{}"));
    Sha256 third =
        report(ISSUER_B, "https://issuer-b.test/r/2", manifest, passed("a", check1Digest, "{}"));

    assertThat(digests(all(ReportFilter.builder().snapshotId(s1.snapshotId()).build())))
        .containsExactly(negative, positive);
    assertThat(digests(all(ReportFilter.builder().assetId(ASSET).build())))
        .containsExactly(second, negative, positive);
    // Both snapshots are of one representation
    assertThat(digests(all(ReportFilter.builder().representationId(s2.representationId()).build())))
        .containsExactly(second, negative, positive);
    assertThat(
            digests(
                all(
                    ReportFilter.builder()
                        .representationId(s2.representationId())
                        .snapshotId(s2.snapshotId())
                        .build())))
        .containsExactly(second);
    assertThat(digests(all(ReportFilter.builder().subjectDigest(null, s1.digest()).build())))
        .containsExactly(third, negative, positive);
    assertThat(digests(all(ReportFilter.builder().subjectDigest("content", s1.digest()).build())))
        .containsExactly(negative, positive);
    assertThat(digests(all(ReportFilter.builder().subjectDigest("manifest", s1.digest()).build())))
        .containsExactly(third);
    // AC-9: AND; no filter lists all
    assertThat(digests(all(ReportFilter.builder().assetId(ASSET).issuer(ISSUER_B).build())))
        .containsExactly(second);
    assertThat(digests(all(ReportFilter.builder().build())))
        .containsExactly(third, second, negative, positive);
    // AC-6
    assertThat(digests(all(ReportFilter.builder().issuer(ISSUER_A).build())))
        .containsExactly(negative, positive);
    // AC-13
    assertThat(all(ReportFilter.builder().snapshotId("https://nowhere.example/s").build()).items())
        .isEmpty();
  }

  @Test
  void itemsCarryTheIndexedFieldsAndStatementsButNoOutcome() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    Sha256 digest =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/1",
            s1,
            passed("a", check1Digest, "{\"b\":2,\"a\":1}"),
            record("b", OTHER, otherDigest, "{}", "earl:failed"),
            passed("c", check1Digest, "{ \"a\" : 1, \"b\" : 2 }"));
    ReportItem item = all(ReportFilter.builder().build()).items().get(0);
    assertThat(item.digest()).isEqualTo(digest);
    assertThat(item.id()).isEqualTo("https://issuer-a.test/r/1");
    assertThat(item.issuer()).isEqualTo(ISSUER_A);
    assertThat(item.kid()).isEqualTo(keyA.kid());
    assertThat(item.equivocation()).isFalse();
    assertThat(item.subject())
        .isEqualTo(
            new ReportItem.Subject(
                s1.assetId(),
                s1.representationId(),
                s1.snapshotId(),
                "content",
                "sha-256",
                s1.digest()));
    assertThat(item.issuedAt()).isEqualTo(Instant.parse("2026-11-02T10:00:00Z"));
    assertThat(item.validFrom()).isEqualTo(Instant.parse("2026-11-02T10:00:00Z"));
    assertThat(item.validUntil()).isEqualTo(Instant.parse("2027-11-02T10:00:00Z"));
    assertThat(item.assessmentEndedAt()).isEqualTo(Instant.parse("2026-11-02T09:58:12Z"));
    // EC-1, EC-2: the two records with JCS-equal parameters are one statement, in record order
    assertThat(item.statements())
        .containsExactly(
            new IndexedStatement(CHECK, "sha-256", check1Digest, "{\"a\":1,\"b\":2}"),
            new IndexedStatement(OTHER, "sha-256", otherDigest, "{}"));
    assertThat(item.statementsTruncated()).isFalse();
    assertThat(item.matches()).isEmpty();
  }

  @Test
  void findsReportsByDefinitionDigestAndParameters() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    Sha256 x1 =
        report(ISSUER_A, "https://issuer-a.test/r/1", s1, passed("a", check1Digest, "{\"x\":1}"));
    Sha256 x2 =
        report(ISSUER_A, "https://issuer-a.test/r/2", s1, passed("a", check2Digest, "{\"x\":1}"));
    Sha256 y1 =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/3",
            s1,
            passed("a", check1Digest, "{\"y\":1}"),
            passed("b", check1Digest, "{\"x\":2}"));
    Sha256 other =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/4",
            s1,
            record("a", OTHER, otherDigest, "{}", "earl:passed"));

    assertThat(digests(all(ReportFilter.builder().definition(CHECK, null, null).build())))
        .containsExactly(y1, x2, x1);
    assertThat(digests(all(ReportFilter.builder().definition(CHECK, check1Digest, null).build())))
        .containsExactly(y1, x1);
    // EC-2: other key order and whitespace match
    assertThat(digests(all(ReportFilter.builder().definition(CHECK, null, "{\"x\":1}").build())))
        .containsExactly(x2, x1);
    assertThat(
            digests(
                all(ReportFilter.builder().definition(CHECK, check1Digest, "{\"x\":1}").build())))
        .containsExactly(x1);
    // EC-3: another digest or other parameters do not match
    assertThat(
            all(ReportFilter.builder().definition(CHECK, check2Digest, "{\"y\":1}").build())
                .items())
        .isEmpty();
    assertThat(digests(all(ReportFilter.builder().definition(OTHER, null, null).build())))
        .containsExactly(other);
    // With a binding filter
    assertThat(
            digests(
                all(
                    ReportFilter.builder()
                        .snapshotId(s1.snapshotId())
                        .definition(CHECK, check1Digest, null)
                        .build())))
        .containsExactly(y1, x1);
  }

  @Test
  void findsReportsByAHeldProfileWithMatchesPerRequirement() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    SearchFixtures.Subject s2 = SearchFixtures.Subject.of(ASSET, "s2");
    // EC-8: one definition in two requirements with different parameters
    Sha256 profile =
        publishProfile(
            "1",
            requirement("dataset-x", CHECK, check1Digest, "{\"dataset\":\"x\"}"),
            requirement("dataset-y", CHECK, check1Digest, "{\"dataset\":\"y\"}"),
            requirement("other", OTHER, otherDigest, "{}"));
    Sha256 both =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/1",
            s1,
            passed("a", check1Digest, "{\"dataset\":\"x\"}"),
            passed("b", check1Digest, "{\"dataset\":\"y\"}"));
    Sha256 negative =
        report(
            ISSUER_B,
            "https://issuer-b.test/r/1",
            s1,
            record("a", OTHER, otherDigest, "{}", "earl:failed"));
    // EC-3: same definition id, other digest; other parameters
    report(
        ISSUER_A,
        "https://issuer-a.test/r/2",
        s1,
        passed("a", check2Digest, "{\"dataset\":\"x\"}"),
        passed("b", check1Digest, "{\"dataset\":\"z\"}"));
    Sha256 elsewhere =
        report(
            ISSUER_A,
            "https://issuer-a.test/r/3",
            s2,
            passed("a", check1Digest, "{\"dataset\":\"y\"}"));

    ReportPage page =
        all(ReportFilter.builder().snapshotId(s1.snapshotId()).profile(PROFILE, profile).build());
    assertThat(digests(page)).containsExactly(negative, both);
    assertThat(page.requirementIds()).containsExactly("dataset-x", "dataset-y", "other");
    assertThat(page.items().get(0).matches()).containsExactly(2);
    assertThat(page.items().get(1).matches()).containsExactly(0, 1);

    ReportPage everywhere = all(ReportFilter.builder().profile(PROFILE, profile).build());
    assertThat(digests(everywhere)).containsExactly(elsewhere, negative, both);
    assertThat(everywhere.items().get(0).matches()).containsExactly(1);

    // A profile the catalogue does not hold
    assertThatThrownBy(() -> all(ReportFilter.builder().profile(PROFILE + "/x", profile).build()))
        .isInstanceOf(ProfileNotFoundException.class);
    assertThatThrownBy(
            () -> all(ReportFilter.builder().profile(CHECK, new Sha256(check1Digest)).build()))
        .isInstanceOf(ProfileNotFoundException.class);
  }

  @Test
  void aHeldProfileWithoutMatchingReportsGivesAnEmptyList() {
    Sha256 profile = publishProfile("1", requirement("r", OTHER, otherDigest, "{}"));
    report(
        ISSUER_A,
        "https://issuer-a.test/r/1",
        SearchFixtures.Subject.of(ASSET, "s1"),
        passed("a", check1Digest, "{}"));
    assertThat(all(ReportFilter.builder().profile(PROFILE, profile).build()).items()).isEmpty();
  }

  @Test
  void findsReportsByAListOfStatements() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    Sha256 a =
        report(
            ISSUER_A, "https://issuer-a.test/r/1", s1, passed("a", check1Digest, "{\"x\":[1,2]}"));
    Sha256 b =
        report(
            ISSUER_B,
            "https://issuer-b.test/r/1",
            s1,
            record("a", OTHER, otherDigest, "{}", "earl:failed"));
    report(ISSUER_B, "https://issuer-b.test/r/2", s1, passed("a", check2Digest, "{}"));
    List<IndexedStatement> statements =
        List.of(
            statement(OTHER, otherDigest, "{ }"),
            statement(CHECK, check1Digest, "{ \"x\" : [ 1, 2 ] }"),
            statement(CHECK, check1Digest, "{\"x\":[2,1]}"));
    ReportPage page = all(ReportFilter.builder().statements(statements).build());
    assertThat(digests(page)).containsExactly(b, a);
    assertThat(page.items().get(0).matches()).containsExactly(0);
    assertThat(page.items().get(1).matches()).containsExactly(1);
    assertThat(page.requirementIds()).isEmpty();
    assertThat(digests(all(ReportFilter.builder().statements(statements).issuer(ISSUER_A).build())))
        .containsExactly(a);
    assertThat(
            digests(
                all(
                    ReportFilter.builder()
                        .statements(statements)
                        .definition(OTHER, null, null)
                        .build())))
        .containsExactly(b);
  }

  @Test
  void pagesNewestFirstWithoutRepeatsOrGaps() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    List<Sha256> stored = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      stored.add(
          report(
              ISSUER_A,
              "https://issuer-a.test/r/" + i,
              s1,
              passed("a", check1Digest, "{}"),
              passed("b", check1Digest, "{\"i\":" + i + "}")));
    }
    List<Sha256> expected = new ArrayList<>(stored).reversed();
    List<IndexedStatement> statements =
        List.of(statement(CHECK, check1Digest, "{}"), statement(CHECK, check1Digest, "{\"i\":3}"));
    for (ReportFilter filter :
        List.of(
            ReportFilter.builder().build(),
            ReportFilter.builder().snapshotId(s1.snapshotId()).build(),
            ReportFilter.builder().definition(CHECK, null, null).build(),
            ReportFilter.builder().statements(statements).build())) {
      List<Sha256> seen = new ArrayList<>();
      String cursor = null;
      int pages = 0;
      do {
        ReportPage page = search.page(filter, cursor, 2);
        seen.addAll(digests(page));
        cursor = page.next();
        pages++;
      } while (cursor != null);
      assertThat(seen).as(filter.toString()).isEqualTo(expected);
      assertThat(pages).isEqualTo(4);
    }
    // A cursor of other filters, or a malformed one
    String next = search.page(ReportFilter.builder().build(), null, 2).next();
    assertThat(next).isNotNull();
    assertThatThrownBy(() -> search.page(ReportFilter.builder().issuer(ISSUER_A).build(), next, 2))
        .isInstanceOf(InvalidSearchCursorException.class);
    for (String bad : List.of("x", "!!", "czEuMS4yLjM", next + "A")) {
      assertThatThrownBy(() -> search.page(ReportFilter.builder().build(), bad, 2))
          .isInstanceOf(InvalidSearchCursorException.class);
    }
  }

  @Test
  void ordersReportsStoredAtTheSameTimeByDigest() throws SQLException {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    for (int i = 0; i < 4; i++) {
      report(ISSUER_A, "https://issuer-a.test/r/" + i, s1, passed("a", check1Digest, "{}"));
    }
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute("UPDATE report_entry SET stored_at = timestamptz '2026-12-06 12:00:00+00'");
      s.execute("UPDATE report_statement SET stored_at = timestamptz '2026-12-06 12:00:00+00'");
    }
    List<Sha256> sorted =
        digests(all(ReportFilter.builder().build())).stream()
            .sorted(java.util.Comparator.comparing(Sha256::hex))
            .toList();
    for (ReportFilter filter :
        List.of(
            ReportFilter.builder().build(),
            ReportFilter.builder().definition(CHECK, null, null).build(),
            ReportFilter.builder()
                .statements(List.of(statement(CHECK, check1Digest, "{}")))
                .build())) {
      List<Sha256> seen = new ArrayList<>();
      String cursor = null;
      do {
        ReportPage page = search.page(filter, cursor, 1);
        seen.addAll(digests(page));
        cursor = page.next();
      } while (cursor != null);
      assertThat(seen).isEqualTo(sorted);
    }
  }

  @Test
  void listsAtMost100StatementsButFindsTheReportByAnyOfThem() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    String[] records =
        IntStream.range(0, 120)
            .mapToObj(i -> passed("r" + i, check1Digest, "{\"i\":" + i + "}"))
            .toArray(String[]::new);
    Sha256 digest = report(ISSUER_A, "https://issuer-a.test/r/1", s1, records);
    ReportItem item = all(ReportFilter.builder().build()).items().get(0);
    assertThat(item.statements()).hasSize(100);
    assertThat(item.statements().get(0).parameters()).isEqualTo("{\"i\":0}");
    assertThat(item.statements().get(99).parameters()).isEqualTo("{\"i\":99}");
    assertThat(item.statementsTruncated()).isTrue();
    // EC-7
    assertThat(
            digests(
                all(ReportFilter.builder().definition(CHECK, check1Digest, "{\"i\":119}").build())))
        .containsExactly(digest);
  }

  @Test
  void listsEveryEquivocatingVariant() {
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    SearchFixtures.Subject s2 = SearchFixtures.Subject.of(ASSET, "s2");
    Sha256 first =
        report(ISSUER_A, "https://issuer-a.test/r/1", s1, passed("a", check1Digest, "{}"));
    Sha256 second =
        report(ISSUER_A, "https://issuer-a.test/r/1", s2, passed("a", check1Digest, "{}"));
    ReportPage page = all(ReportFilter.builder().definition(CHECK, check1Digest, "{}").build());
    assertThat(digests(page)).containsExactly(second, first);
    assertThat(page.items()).allMatch(ReportItem::equivocation);
  }

  @Test
  void findsProfilesByPurposeAndDefinition() {
    Sha256 p1 =
        publishProfile(
            "1",
            requirement("a", CHECK, check1Digest, "{\"x\":1}"),
            requirement("b", CHECK, check1Digest, "{\"x\":2}"),
            requirement("c", OTHER, otherDigest, "{}"));
    Sha256 p2 = publishProfile("2", requirement("a", CHECK, check2Digest, "{}"));
    String otherPurpose =
        profile(
            PROFILE + "/other",
            "1",
            "https://purposes.example/other",
            List.of(requirement("a", OTHER, otherDigest, "{}")));
    Sha256 p3 = publication.publishProfile(PUBLISHER, bytes(otherPurpose), null).digest();

    ProfilePage page = profiles.page(new ProfileFilter(null, null, null), null, 100);
    assertThat(page.items().stream().map(ProfileItem::digest)).containsExactly(p3, p2, p1);
    ProfileItem item = page.items().get(2);
    assertThat(item.id()).isEqualTo(PROFILE);
    assertThat(item.version()).isEqualTo("1");
    assertThat(item.name()).isEqualTo("Profile 1");
    assertThat(item.purposeId()).isEqualTo(PURPOSE);
    assertThat(item.definitions())
        .containsExactly(
            new ProfileItem.DefinitionRef(CHECK, "sha-256", check1Digest),
            new ProfileItem.DefinitionRef(OTHER, "sha-256", otherDigest));

    assertThat(ids(new ProfileFilter(PURPOSE, null, null))).containsExactly(p2, p1);
    assertThat(ids(new ProfileFilter(null, CHECK, null))).containsExactly(p2, p1);
    assertThat(ids(new ProfileFilter(null, CHECK, check1Digest))).containsExactly(p1);
    assertThat(ids(new ProfileFilter(null, OTHER, null))).containsExactly(p3, p1);
    assertThat(ids(new ProfileFilter(PURPOSE, OTHER, null))).containsExactly(p1);
    assertThat(ids(new ProfileFilter(PURPOSE, OTHER, otherDigest))).containsExactly(p1);
    assertThat(ids(new ProfileFilter("https://purposes.example/none", null, null))).isEmpty();

    // Paging with limit 1
    for (ProfileFilter filter :
        List.of(
            new ProfileFilter(null, null, null),
            new ProfileFilter(null, CHECK, null),
            new ProfileFilter(PURPOSE, null, null))) {
      List<Sha256> seen = new ArrayList<>();
      String cursor = null;
      do {
        ProfilePage onePage = profiles.page(filter, cursor, 1);
        onePage.items().forEach(p -> seen.add(p.digest()));
        cursor = onePage.next();
      } while (cursor != null);
      assertThat(seen).isEqualTo(ids(filter));
    }
    String next = profiles.page(new ProfileFilter(null, null, null), null, 1).next();
    assertThat(next).isNotNull();
    assertThatThrownBy(() -> profiles.page(new ProfileFilter(PURPOSE, null, null), next, 1))
        .isInstanceOf(InvalidSearchCursorException.class);
  }

  @Test
  void aStoredProfileIsIndexedOnceAndARefusedOneNotAtAll() throws SQLException {
    publishProfile("1", requirement("a", CHECK, check1Digest, "{}"));
    publishProfile("1", requirement("a", CHECK, check1Digest, "{}"));
    assertThat(count("profile_entry")).isEqualTo(1);
    assertThat(count("profile_requirement")).isEqualTo(1);
    assertThat(count("profile_definition")).isEqualTo(1);
    String unresolved =
        profile(PROFILE, "2", PURPOSE, List.of(requirement("a", CHECK, "0".repeat(64), "{}")));
    assertThatThrownBy(() -> publication.publishProfile(PUBLISHER, bytes(unresolved), null))
        .isInstanceOf(RuntimeException.class);
    assertThat(count("profile_entry")).isEqualTo(1);
  }

  @Test
  void refusesInvalidFilterCombinations() {
    assertThatThrownBy(() -> ReportFilter.builder().subjectDigest("content", null).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().subjectDigest("other", "0".repeat(64)).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().subjectDigest(null, "0").build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().definition(null, "0".repeat(64), null).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().definition(null, null, "{}").build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().definition(CHECK, "x", null).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ReportFilter.builder().profile(PROFILE, null).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            ReportFilter.builder()
                .profile(PROFILE, new Sha256("0".repeat(64)))
                .statements(List.of(statement(CHECK, check1Digest, "{}")))
                .build())
        .isInstanceOf(IllegalArgumentException.class);
    List<IndexedStatement> tooMany =
        java.util.Collections.nCopies(1001, statement(CHECK, check1Digest, "{}"));
    assertThatThrownBy(() -> ReportFilter.builder().statements(tooMany).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ProfileFilter(null, null, "0".repeat(64)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ProfileFilter(null, CHECK, "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> search.page(ReportFilter.builder().build(), null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> profiles.page(new ProfileFilter(null, null, null), null, 1001))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private List<Sha256> ids(ProfileFilter filter) {
    return profiles.page(filter, null, 1000).items().stream().map(ProfileItem::digest).toList();
  }
}
