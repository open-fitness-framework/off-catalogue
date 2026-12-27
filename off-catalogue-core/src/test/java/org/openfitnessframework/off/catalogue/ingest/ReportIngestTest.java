package org.openfitnessframework.off.catalogue.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.ReportRefusedException.Reason;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.openfitnessframework.off.core.ViolationCode;
import org.slf4j.LoggerFactory;

/** PROJ-7 AC-1 to AC-4, AC-7 to AC-16, EC-1, EC-2, EC-7, EC-8 against embedded PostgreSQL. */
class ReportIngestTest {

  private static final Publisher PUBLISHER = new Publisher("issuer-pipeline", "Issuer Pipeline");
  private static final Publisher RELAY = new Publisher("relay", null);
  private static final String ISSUER = "https://issuer.test/jwks";
  private static final String ID = "https://issuer.test/reports/1";

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private ReportRecords records;
  private ReportIngest ingest;
  private final Map<String, Object> answers = new ConcurrentHashMap<>();
  private final AtomicInteger fetches = new AtomicInteger();
  private ListAppender<ILoggingEvent> logs;

  private final TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");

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
    Clock clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
    store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
    records = new ReportRecords(pool);
    IssuerKeys keys = new IssuerKeys(this::fetch, new MutableClock(), IssuerKeys.Settings.DEFAULTS);
    ingest = new ReportIngest(store, records, keys, clock);
    answers.put(ISSUER, TestReports.jwksOf(key));
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ReportIngest.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(ReportIngest.class)).detachAppender(logs);
    pool.close();
  }

  private byte[] fetch(String issuer) throws FetchException {
    fetches.incrementAndGet();
    Object answer = answers.get(issuer);
    if (answer instanceof FetchException e) {
      throw e;
    }
    if (answer instanceof byte[] bytes) {
      return bytes;
    }
    throw new FetchException("status 404");
  }

  private byte[] report(String issuer, String id, int variant) {
    return TestReports.sign(key, TestReports.payload(issuer, id, variant));
  }

  private ReportRefusedException refused(byte[] jws) {
    try {
      ingest.ingest(PUBLISHER, jws, null);
    } catch (ReportRefusedException e) {
      return e;
    }
    throw new AssertionError("not refused");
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
  void storesANewReportExactlyAsReceivedUnderItsId() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);

    ReportIngest.Ingested result = ingest.ingest(PUBLISHER, jws, null);

    assertThat(result.created()).isTrue();
    assertThat(result.artifact().digest()).isEqualTo(Sha256.of(jws));
    assertThat(result.artifact().type()).isEqualTo(ArtifactType.REPORT);
    assertThat(result.artifact().mediaType()).isEqualTo("application/vc+jwt");
    assertThat(result.report()).isEqualTo(new ReportInfo(ID, ISSUER, key.kid(), false));
    assertThat(store.isHeldUnder(ID, result.artifact().digest())).isTrue();
    try (InputStream in = store.open(result.artifact())) {
      assertThat(in.readAllBytes()).isEqualTo(jws);
    }
    assertThat(records.find(result.artifact().digest())).contains(result.report());
  }

  @Test
  void anIdenticalReingestChangesNothingAndFetchesNoJwks() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);
    ingest.ingest(PUBLISHER, jws, null);
    int before = fetches.get();
    answers.put(ISSUER, new FetchException("connection failed", true));

    // Another publisher: report ids have no owner
    ReportIngest.Ingested again = ingest.ingest(RELAY, jws, Sha256.of(jws).hex());

    assertThat(again.created()).isFalse();
    assertThat(fetches).hasValue(before);
    assertThat(count("report")).isEqualTo(1);
    assertThat(count("artifact_provenance")).isEqualTo(1);
  }

  @Test
  void aResignedReportIsANewDigestWithoutEquivocation() {
    byte[] payload = TestReports.payload(ISSUER, ID, 1);
    byte[] first = TestReports.sign(key, payload);
    // The same payload after JCS, other bytes: re-serialised with whitespace, signed again
    byte[] spaced =
        new String(payload, StandardCharsets.UTF_8)
            .replace("{\"@context\"", "{ \"@context\"")
            .getBytes(StandardCharsets.UTF_8);
    byte[] second = TestReports.sign(key, spaced);

    ReportIngest.Ingested a = ingest.ingest(PUBLISHER, first, null);
    ReportIngest.Ingested b = ingest.ingest(PUBLISHER, second, null);

    assertThat(b.created()).isTrue();
    assertThat(b.artifact().digest()).isNotEqualTo(a.artifact().digest());
    assertThat(a.report().equivocation()).isFalse();
    assertThat(b.report().equivocation()).isFalse();
    assertThat(records.find(a.artifact().digest()).orElseThrow().equivocation()).isFalse();
    assertThat(logs.list).noneMatch(e -> LogEvents.text(e).startsWith("report.equivocation"));
  }

  @Test
  void aSecondPayloadUnderTheSameIssuerAndIdIsAnEquivocation() {
    ReportIngest.Ingested a = ingest.ingest(PUBLISHER, report(ISSUER, ID, 1), null);
    ReportIngest.Ingested b = ingest.ingest(RELAY, report(ISSUER, ID, 2), null);

    assertThat(b.created()).isTrue();
    assertThat(b.report().equivocation()).isTrue();
    assertThat(records.find(a.artifact().digest()).orElseThrow().equivocation()).isTrue();
    assertThat(logs.list)
        .extracting(LogEvents::text)
        .anyMatch(m -> m.startsWith("report.equivocation issuer=https://issuer.test/jwks digests="))
        .anyMatch(m ->
            m.contains(a.artifact().digest().hex()) && m.contains(b.artifact().digest().hex()));

    // EC-8: a third variant equal to the first after JCS is flagged too
    byte[] third = TestReports.sign(key, TestReports.payload(ISSUER, ID, 1));
    ReportIngest.Ingested c = ingest.ingest(PUBLISHER, third, null);
    assertThat(c.report().equivocation()).isTrue();
    assertThat(records.find(a.artifact().digest()).orElseThrow().equivocation()).isTrue();
  }

  @Test
  void twoVariantsAtTheSameTimeAreBothStoredAndFlagged() throws Exception {
    ExecutorService threads = Executors.newFixedThreadPool(2);
    CyclicBarrier start = new CyclicBarrier(2);
    try {
      List<Future<ReportIngest.Ingested>> results = new ArrayList<>();
      for (int variant = 1; variant <= 2; variant++) {
        byte[] jws = report(ISSUER, ID, variant);
        results.add(
            threads.submit(() -> {
              start.await();
              return ingest.ingest(PUBLISHER, jws, null);
            }));
      }
      // Both must have committed before either is read: equivocation is computed on read
      List<ReportIngest.Ingested> done = new ArrayList<>();
      for (Future<ReportIngest.Ingested> result : results) {
        done.add(result.get());
      }
      for (ReportIngest.Ingested ingested : done) {
        assertThat(ingested.created()).isTrue();
        assertThat(records.find(ingested.artifact().digest()).orElseThrow().equivocation())
            .isTrue();
      }
    } finally {
      threads.shutdownNow();
    }
    assertThat(logs.list)
        .filteredOn(e -> LogEvents.text(e).startsWith("report.equivocation"))
        .hasSize(1);
  }

  @Test
  void theSameIdFromAnotherIssuerIsNoEquivocation() {
    String other = "https://other.test/jwks";
    answers.put(other, TestReports.jwksOf(key));
    ReportIngest.Ingested a = ingest.ingest(PUBLISHER, report(ISSUER, ID, 1), null);
    ReportIngest.Ingested b = ingest.ingest(PUBLISHER, report(other, ID, 2), null);

    assertThat(b.report().equivocation()).isFalse();
    assertThat(records.find(a.artifact().digest()).orElseThrow().equivocation()).isFalse();
    assertThat(store.isHeldUnder(ID, a.artifact().digest())).isTrue();
    assertThat(store.isHeldUnder(ID, b.artifact().digest())).isTrue();
  }

  @Test
  void offCoreViolationsArePassedThroughUnchanged() throws SQLException {
    byte[] jws = report(ISSUER, ID, 1);
    // EC-1: a trailing line break
    byte[] newline = java.util.Arrays.copyOf(jws, jws.length + 1);
    newline[jws.length] = '\n';
    ReportRefusedException e = refused(newline);
    assertThat(e.reason()).isEqualTo(Reason.VIOLATIONS);
    assertThat(e.violations())
        .extracting(v -> v.code())
        .containsExactly(ViolationCode.MALFORMED_JWS);

    // Forged: signed by another key under the same kid
    TestReports.IssuerKey forger = TestReports.generate(key.kid());
    e = refused(TestReports.sign(forger, TestReports.payload(ISSUER, ID, 1)));
    assertThat(e.violations())
        .extracting(v -> v.code())
        .containsExactly(ViolationCode.INVALID_SIGNATURE);
    assertThat(e.violations().get(0).pointer()).isEmpty();

    // A structure violation, with its pointer
    byte[] payload =
        new String(TestReports.payload(ISSUER, ID, 1), StandardCharsets.UTF_8)
            .replace("\"validFrom\"", "\"unexpected\":1,\"validFrom\"")
            .getBytes(StandardCharsets.UTF_8);
    e = refused(TestReports.sign(key, payload));
    assertThat(e.violations())
        .anySatisfy(v -> {
          assertThat(v.code()).isEqualTo(ViolationCode.UNKNOWN_MEMBER);
          assertThat(v.pointer()).isEqualTo("/unexpected");
        });
    assertThat(count("report")).isZero();
    assertThat(count("artifact")).isZero();
  }

  @Test
  void aReportWhoseAssessmentEndsAfterItsIssueIsRefused() throws SQLException {
    byte[] payload =
        new String(TestReports.payload(ISSUER, ID, 1), StandardCharsets.UTF_8)
            .replace("\"endedAt\":\"2026-11-02T09:58:12Z\"", "\"endedAt\":\"2026-11-02T10:00:01Z\"")
            .getBytes(StandardCharsets.UTF_8);
    ReportRefusedException e = refused(TestReports.sign(key, payload));
    assertThat(e.reason()).isEqualTo(Reason.VIOLATIONS);
    assertThat(e.violations())
        .extracting(v -> v.code())
        .containsExactly(ViolationCode.VALIDITY_ORDER);
    assertThat(count("report")).isZero();
    assertThat(count("artifact")).isZero();
  }

  @Test
  void anRs256ReportIsRefusedWithoutFetchingAJwks() {
    ReportRefusedException e =
        refused(TestReports.rs256(key.kid(), TestReports.payload(ISSUER, ID, 1)));
    assertThat(e.violations())
        .extracting(v -> v.code())
        .containsExactly(ViolationCode.UNSUPPORTED_ALGORITHM);
    assertThat(fetches).hasValue(0);
  }

  @Test
  void anUnknownKidIsOffCoresUnknownKey() {
    TestReports.IssuerKey other = TestReports.generate("https://issuer.test/keys/unknown");
    ReportRefusedException e = refused(TestReports.sign(other, TestReports.payload(ISSUER, ID, 1)));
    assertThat(e.reason()).isEqualTo(Reason.VIOLATIONS);
    assertThat(e.violations()).extracting(v -> v.code()).containsExactly(ViolationCode.UNKNOWN_KEY);
  }

  @Test
  void anIssuerWithoutUsableJwksIsRefusedPermanentlyOrTemporarily() {
    answers.put(ISSUER, new FetchException("status 404"));
    assertThat(refused(report(ISSUER, ID, 1)).reason()).isEqualTo(Reason.ISSUER_JWKS_UNUSABLE);

    String down = "https://down.test/jwks";
    answers.put(down, new FetchException("status 503", true));
    assertThat(refused(report(down, ID, 1)).reason()).isEqualTo(Reason.ISSUER_JWKS_UNAVAILABLE);
  }

  @Test
  void payloadViolationsWinOverAFailedFetch() {
    String down = "https://down.test/jwks";
    answers.put(down, new FetchException("status 503", true));
    byte[] payload =
        new String(TestReports.payload(down, ID, 1), StandardCharsets.UTF_8)
            .replace("\"validFrom\"", "\"unexpected\":1,\"validFrom\"")
            .getBytes(StandardCharsets.UTF_8);
    ReportRefusedException e = refused(TestReports.sign(key, payload));
    assertThat(e.reason()).isEqualTo(Reason.VIOLATIONS);
    assertThat(e.violations())
        .extracting(v -> v.code())
        .contains(ViolationCode.UNKNOWN_MEMBER, ViolationCode.UNKNOWN_KEY);
  }

  @Test
  void anIdLongerThan2048CharactersIsRefused() throws SQLException {
    String longId = "https://issuer.test/reports/" + "a".repeat(2048);
    ReportRefusedException e = refused(report(ISSUER, longId, 1));
    assertThat(e.reason()).isEqualTo(Reason.ID_NOT_ACCEPTED);
    assertThat(count("artifact")).isZero();
  }

  @Test
  void anIdOfAnotherTypeOrBytesOfAnotherTypeConflict() throws Exception {
    String profileId = "https://issuer.test/profiles/1";
    store.store(
        PUBLISHER,
        new StoreRequest("profile", "application/json", profileId, null),
        new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
    assertThatThrownBy(() -> ingest.ingest(PUBLISHER, report(ISSUER, profileId, 1), null))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e ->
                assertThat(e.reason())
                    .isEqualTo(StoreRejectedException.Reason.CONFLICTING_ID_TYPE));

    byte[] jws = report(ISSUER, ID, 1);
    store.store(
        PUBLISHER,
        new StoreRequest("profile", "application/json", "https://issuer.test/profiles/2", null),
        new ByteArrayInputStream(jws));
    assertThatThrownBy(() -> ingest.ingest(PUBLISHER, jws, null))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.CONFLICTING_TYPE));
    assertThat(count("report")).isZero();
  }

  @Test
  void aDigestMismatchIsRefusedBeforeAnything() {
    assertThatThrownBy(() -> ingest.ingest(PUBLISHER, report(ISSUER, ID, 1), "0".repeat(64)))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.DIGEST_MISMATCH));
    assertThat(fetches).hasValue(0);
  }

  @Test
  void seriesAndLockKeysAreStable() {
    String series = ReportRecords.series(ISSUER, ID);
    assertThat(series).matches("[0-9a-f]{64}").isNotEqualTo(ReportRecords.series(ISSUER + "x", ID));
    // issuer and id are separated: moving characters between them changes the key
    assertThat(ReportRecords.series("ab", "c")).isNotEqualTo(ReportRecords.series("a", "bc"));
    assertThat(ReportRecords.lockKey("ffffffffffffffff" + "0".repeat(48))).isEqualTo(-1L);
  }
}
