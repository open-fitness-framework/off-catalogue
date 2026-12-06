package org.openfitnessframework.off.catalogue.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.ReportRefusedException;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/**
 * PROJ-9 AC-1 to AC-5, AC-7 to AC-11 (core part), EC-1 to EC-7: the directory as the ingest of
 * PROJ-7 maintains it, on embedded PostgreSQL.
 */
class IssuerDirectoryTest {

  private static final Publisher PUBLISHER = new Publisher("issuer-pipeline", "Issuer Pipeline");
  private static final Instant START = Instant.parse("2026-12-06T12:00:00Z");
  private static final String A = "https://a.issuer.test/jwks";
  private static final String B = "https://b.issuer.test/jwks";

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ReportIngest ingest;
  private IssuerDirectory directory;
  private final TestClock clock = new TestClock(START);
  private final Map<String, byte[]> jwks = new ConcurrentHashMap<>();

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
    ArtifactStore store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
    IssuerKeys keys = new IssuerKeys(this::fetch, clock, IssuerKeys.Settings.DEFAULTS);
    ingest = new ReportIngest(store, new ReportRecords(pool), keys, clock);
    directory = new IssuerDirectory(pool);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private byte[] fetch(String issuer) throws FetchException {
    byte[] document = jwks.get(issuer);
    if (document == null) {
      throw new FetchException("status 404");
    }
    return document;
  }

  private TestReports.IssuerKey[] serve(String issuer, int keyCount) {
    TestReports.IssuerKey[] keys = new TestReports.IssuerKey[keyCount];
    for (int i = 0; i < keyCount; i++) {
      keys[i] = TestReports.generate(issuer + "/keys/" + (i + 1));
    }
    jwks.put(issuer, TestReports.jwksOf(keys));
    return keys;
  }

  private static String id(String issuer, int n) {
    return issuer.replace("/jwks", "/reports/" + n);
  }

  private static byte[] report(TestReports.IssuerKey key, String issuer, int n, int variant) {
    return TestReports.sign(key, TestReports.payload(issuer, id(issuer, n), variant));
  }

  private ReportIngest.Ingested store(byte[] jws) {
    return ingest.ingest(PUBLISHER, jws, null);
  }

  private List<IssuerEntry> all() {
    return directory.page(IssuerFilter.all(), null, 1000).entries();
  }

  private IssuerEntry entry(String issuer) {
    List<IssuerEntry> found = directory.page(IssuerFilter.issuer(issuer), null, 10).entries();
    assertThat(found).hasSize(1);
    return found.get(0);
  }

  @Test
  void listsAnIssuerFromItsFirstStoredReportWithEveryField() {
    TestReports.IssuerKey key = serve(A, 1)[0];
    assertThat(all()).isEmpty();

    store(report(key, A, 1, 1));

    IssuerEntry entry = entry(A);
    assertThat(entry.issuer()).isEqualTo(A);
    assertThat(entry.jwksUrl()).isEqualTo(A);
    assertThat(entry.firstReportAt()).isEqualTo(START);
    assertThat(entry.lastReportAt()).isEqualTo(START);
    assertThat(entry.reportCount()).isEqualTo(1);
    assertThat(entry.kids()).containsExactly(new KidUse(key.kid(), START, START));
    assertThat(entry.kidsTruncated()).isFalse();
  }

  @Test
  void countsOnlyNewIdsAndUpdatesTheLastReportAndTheKid() {
    TestReports.IssuerKey key = serve(A, 1)[0];
    byte[] first = report(key, A, 1, 1);
    store(first);

    // A re-signed report: same payload, new signature, new digest
    clock.advance(Duration.ofMinutes(1));
    byte[] payload = TestReports.payload(A, id(A, 1), 1);
    byte[] resigned = TestReports.sign(key, payload);
    assertThat(Sha256.of(resigned)).isNotEqualTo(Sha256.of(first));
    store(resigned);
    IssuerEntry afterResign = entry(A);
    assertThat(afterResign.reportCount()).isEqualTo(1);
    assertThat(afterResign.lastReportAt()).isEqualTo(START.plus(Duration.ofMinutes(1)));
    assertThat(afterResign.kids().get(0).lastReportAt())
        .isEqualTo(START.plus(Duration.ofMinutes(1)));

    // An equivocation variant under the same id
    clock.advance(Duration.ofMinutes(1));
    assertThat(store(report(key, A, 1, 2)).report().equivocation()).isTrue();
    assertThat(entry(A).reportCount()).isEqualTo(1);
    assertThat(entry(A).lastReportAt()).isEqualTo(START.plus(Duration.ofMinutes(2)));

    // A new id
    clock.advance(Duration.ofMinutes(1));
    store(report(key, A, 2, 1));
    IssuerEntry afterNewId = entry(A);
    assertThat(afterNewId.reportCount()).isEqualTo(2);
    assertThat(afterNewId.firstReportAt()).isEqualTo(START);
    assertThat(afterNewId.lastReportAt()).isEqualTo(START.plus(Duration.ofMinutes(3)));

    // An identical re-ingest changes nothing
    clock.advance(Duration.ofMinutes(1));
    assertThat(store(first).created()).isFalse();
    assertThat(entry(A)).isEqualTo(afterNewId);
  }

  @Test
  void countsTheSameIdOnceForEachIssuer() {
    TestReports.IssuerKey a = serve(A, 1)[0];
    TestReports.IssuerKey b = serve(B, 1)[0];
    String shared = "https://reports.test/shared";

    store(TestReports.sign(a, TestReports.payload(A, shared, 1)));
    store(TestReports.sign(b, TestReports.payload(B, shared, 1)));
    store(TestReports.sign(b, TestReports.payload(B, shared, 2)));

    assertThat(entry(A).reportCount()).isEqualTo(1);
    assertThat(entry(B).reportCount()).isEqualTo(1);
    assertThat(all()).extracting(IssuerEntry::issuer).containsExactly(A, B);
  }

  @Test
  void listsTheNewKeyFirstAfterARotationAndKeepsTheOldKeyWithItsLastUse() {
    TestReports.IssuerKey[] keys = serve(A, 2);
    store(report(keys[0], A, 1, 1));
    clock.advance(Duration.ofMinutes(1));
    store(report(keys[0], A, 2, 1));
    clock.advance(Duration.ofMinutes(1));
    store(report(keys[1], A, 3, 1));

    Instant t1 = START.plus(Duration.ofMinutes(1));
    Instant t2 = START.plus(Duration.ofMinutes(2));
    assertThat(entry(A).kids())
        .containsExactly(new KidUse(keys[1].kid(), t2, t2), new KidUse(keys[0].kid(), START, t1));

    clock.advance(Duration.ofMinutes(1));
    store(report(keys[0], A, 4, 1));
    Instant t3 = START.plus(Duration.ofMinutes(3));
    assertThat(entry(A).kids())
        .containsExactly(new KidUse(keys[0].kid(), START, t3), new KidUse(keys[1].kid(), t2, t2));
  }

  @Test
  void listsThe100MostRecentlyUsedKeysAndSaysWhenThereAreMore() {
    TestReports.IssuerKey[] keys = serve(A, 101);
    for (int i = 0; i < 100; i++) {
      store(report(keys[i], A, i, 1));
      clock.advance(Duration.ofSeconds(1));
    }
    IssuerEntry exactly100 = entry(A);
    assertThat(exactly100.kids()).hasSize(100);
    assertThat(exactly100.kidsTruncated()).isFalse();

    store(report(keys[100], A, 100, 1));
    IssuerEntry entry = entry(A);
    assertThat(entry.kidsTruncated()).isTrue();
    assertThat(entry.kids()).hasSize(100);
    assertThat(entry.kids().get(0).kid()).isEqualTo(keys[100].kid());
    assertThat(entry.kids().get(99).kid()).isEqualTo(keys[1].kid());
    assertThat(entry.kids()).extracting(KidUse::kid).doesNotContain(keys[0].kid());
    assertThat(entry.reportCount()).isEqualTo(101);
  }

  @Test
  void ordersKeysWithTheSameLastUseByKid() {
    TestReports.IssuerKey[] keys = serve(A, 3);
    // The clock stands still: three keys with the same last use
    store(report(keys[2], A, 1, 1));
    store(report(keys[0], A, 2, 1));
    store(report(keys[1], A, 3, 1));

    assertThat(entry(A).kids())
        .extracting(KidUse::kid)
        .containsExactly(keys[0].kid(), keys[1].kid(), keys[2].kid());
  }

  @Test
  void leavesTheDirectoryUnchangedWhenAnIngestIsRefused() {
    // No JWKS at all: refused for an issuer seen for the first time
    TestReports.IssuerKey stranger = TestReports.generate(B + "/keys/1");
    assertThatThrownBy(() -> store(report(stranger, B, 1, 1)))
        .isInstanceOf(ReportRefusedException.class);
    assertThat(all()).isEmpty();

    // A key the issuer does not publish: refused, the known issuer's entry stays as it was
    TestReports.IssuerKey key = serve(A, 1)[0];
    store(report(key, A, 1, 1));
    IssuerEntry before = entry(A);
    clock.advance(Duration.ofMinutes(1));
    TestReports.IssuerKey other = TestReports.generate(A + "/keys/other");
    assertThatThrownBy(() -> store(report(other, A, 2, 1)))
        .isInstanceOf(ReportRefusedException.class);
    assertThat(all()).containsExactly(before);
  }

  @Test
  void keepsTheEntryWhenTheJwksDisappears() {
    TestReports.IssuerKey key = serve(A, 1)[0];
    store(report(key, A, 1, 1));
    IssuerEntry before = entry(A);
    jwks.remove(A);
    clock.advance(Duration.ofHours(1));

    assertThat(all()).containsExactly(before);
  }

  @Test
  void createsExactlyOneEntryForTwoFirstReportsAtTheSameTime() throws Exception {
    TestReports.IssuerKey key = serve(A, 1)[0];
    byte[] one = report(key, A, 1, 1);
    byte[] two = report(key, A, 2, 1);
    // Two variants of a third id at the same time count once
    byte[] threeA = report(key, A, 3, 1);
    byte[] threeB = report(key, A, 3, 2);
    List<byte[]> reports = List.of(one, two, threeA, threeB);
    ExecutorService pool = Executors.newFixedThreadPool(reports.size());
    try {
      CyclicBarrier barrier = new CyclicBarrier(reports.size());
      List<Future<ReportIngest.Ingested>> results = new ArrayList<>();
      for (byte[] jws : reports) {
        results.add(
            pool.submit(() -> {
              barrier.await();
              return store(jws);
            }));
      }
      for (Future<ReportIngest.Ingested> result : results) {
        assertThat(result.get().created()).isTrue();
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(all()).hasSize(1);
    assertThat(entry(A).reportCount()).isEqualTo(3);
    assertThat(entry(A).kids()).hasSize(1);
  }

  @Test
  void storesAnIssuerOfTheLongestLength() {
    StringBuilder path = new StringBuilder();
    java.util.Random random = new java.util.Random(9);
    String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~";
    String base = "https://long.issuer.test/";
    while (base.length() + path.length() < IssuerFilter.MAX_LENGTH) {
      path.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    String issuer = base + path;
    assertThat(issuer).hasSize(2048);
    // A kid far longer than an index entry may be
    String kid = "https://long.issuer.test/keys/" + "k".repeat(10_000);

    Jdbi.create(pool)
        .useTransaction(handle ->
            IssuerDirectory.recordReport(
                handle,
                new IssuerDirectory.StoredReport(
                    Sha256.of(new byte[] {1}), issuer, kid, "0".repeat(64), START)));

    IssuerEntry entry = entry(issuer);
    assertThat(entry.reportCount()).isEqualTo(1);
    assertThat(entry.kids()).containsExactly(new KidUse(kid, START, START));
    assertThat(directory.page(IssuerFilter.prefix(issuer), null, 10).entries()).hasSize(1);
  }

  // --- pages and filters (entries written directly: the read side only) ---

  private void list(String... issuers) {
    Jdbi.create(pool)
        .useHandle(handle -> {
          for (String issuer : issuers) {
            OffsetDateTime at = OffsetDateTime.ofInstant(START, ZoneOffset.UTC);
            handle.execute(
                "INSERT INTO issuer_entry (issuer, first_report_at, last_report_at, report_count)"
                    + " VALUES (?, ?, ?, 1)",
                issuer,
                at,
                at);
          }
        });
  }

  private List<String> collect(IssuerFilter filter, int limit) {
    List<String> issuers = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      IssuerPage page = directory.page(filter, cursor, limit);
      assertThat(page.entries()).hasSizeLessThanOrEqualTo(limit);
      if (page.next() != null) {
        assertThat(page.entries()).hasSize(limit);
      }
      page.entries().forEach(e -> issuers.add(e.issuer()));
      cursor = page.next();
      pages++;
    } while (cursor != null && pages < 100);
    return issuers;
  }

  private static final String[] ISSUERS = {
    "https://b.test/x",
    "http://a.test/jwks",
    "https://a.test/jwks",
    "https://a.test/jwks/",
    "https://a.test/jwks/2",
    "https://a.test/jwkt",
    "https://a.test/jwk",
    "https://A.test/jwks",
    "https://a.test/j%C3%A4",
    "urn:example:issuer",
  };

  @Test
  void pagesAllIssuersInByteOrderWithoutRepeatingOrSkippingOne() {
    list(ISSUERS);
    List<String> sorted = java.util.Arrays.stream(ISSUERS).sorted().toList();

    assertThat(collect(IssuerFilter.all(), 1)).containsExactlyElementsOf(sorted);
    assertThat(collect(IssuerFilter.all(), 3)).containsExactlyElementsOf(sorted);
    assertThat(collect(IssuerFilter.all(), 1000)).containsExactlyElementsOf(sorted);
    IssuerPage last = directory.page(IssuerFilter.all(), null, ISSUERS.length);
    assertThat(last.next()).isNull();
  }

  @Test
  void findsExactlyOneIssuerOrNone() {
    list(ISSUERS);
    assertThat(collect(IssuerFilter.issuer("https://a.test/jwks"), 1))
        .containsExactly("https://a.test/jwks");
    assertThat(collect(IssuerFilter.issuer("https://a.test/j%C3%A4"), 1))
        .containsExactly("https://a.test/j%C3%A4");
    assertThat(collect(IssuerFilter.issuer("https://a.test/JWKS"), 1)).isEmpty();
  }

  @Test
  void findsEveryIssuerWithAPrefixInTheSameOrderAndPages() {
    list(ISSUERS);
    assertThat(collect(IssuerFilter.prefix("https://a.test/jwks"), 1))
        .containsExactly("https://a.test/jwks", "https://a.test/jwks/", "https://a.test/jwks/2");
    assertThat(collect(IssuerFilter.prefix("https://"), 2))
        .containsExactlyElementsOf(
            java.util.Arrays.stream(ISSUERS)
                .filter(i -> i.startsWith("https://"))
                .sorted()
                .toList());
    assertThat(collect(IssuerFilter.prefix("https://a.test/j%"), 1))
        .containsExactly("https://a.test/j%C3%A4");
    assertThat(collect(IssuerFilter.prefix("x"), 1)).isEmpty();
    assertThat(collect(IssuerFilter.prefix("\0"), 1)).isEmpty();
    assertThat(collect(IssuerFilter.prefix("􏿿"), 1)).isEmpty();
    assertThat(collect(IssuerFilter.prefix("ä"), 1)).isEmpty();
  }

  @Test
  void refusesACursorOfOtherFiltersOrAMalformedOne() {
    list(ISSUERS);
    String cursor = directory.page(IssuerFilter.prefix("https://"), null, 1).next();
    assertThat(cursor).isNotNull();

    assertThatThrownBy(() -> directory.page(IssuerFilter.all(), cursor, 1))
        .isInstanceOf(InvalidIssuerCursorException.class);
    assertThatThrownBy(() -> directory.page(IssuerFilter.prefix("https://a"), cursor, 1))
        .isInstanceOf(InvalidIssuerCursorException.class);
    assertThatThrownBy(() -> directory.page(IssuerFilter.issuer("https://a.test/jwks"), cursor, 1))
        .isInstanceOf(InvalidIssuerCursorException.class);
    for (String bad : List.of("%%%", "abc", "aTEuMC4w", "", "aTEuMTIzNA")) {
      assertThatThrownBy(() -> directory.page(IssuerFilter.all(), bad, 1))
          .isInstanceOf(InvalidIssuerCursorException.class);
    }
    assertThatThrownBy(() -> directory.page(IssuerFilter.all(), null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> directory.page(IssuerFilter.all(), null, 1001))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
