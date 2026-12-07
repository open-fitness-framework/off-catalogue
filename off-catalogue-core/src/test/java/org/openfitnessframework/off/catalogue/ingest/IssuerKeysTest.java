package org.openfitnessframework.off.catalogue.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys.Status;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.slf4j.LoggerFactory;

/** PROJ-7 AC-8 to AC-12, AC-20, EC-3, EC-5, EC-9, EC-10: the issuer JWKS cache. */
class IssuerKeysTest {

  private static final String ISSUER = "https://issuer.test/jwks?tenant=secret";

  private final MutableClock clock = new MutableClock();
  private final Map<String, AtomicInteger> fetches = new ConcurrentHashMap<>();
  private final Map<String, Object> answers = new ConcurrentHashMap<>();
  private ListAppender<ILoggingEvent> logs;

  private final TestReports.IssuerKey first = TestReports.generate("https://issuer.test/keys/1");
  private final TestReports.IssuerKey second = TestReports.generate("https://issuer.test/keys/2");

  @BeforeEach
  void captureLogs() {
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(IssuerKeys.class)).addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    ((Logger) LoggerFactory.getLogger(IssuerKeys.class)).detachAppender(logs);
  }

  private byte[] source(String issuer) throws FetchException {
    fetches.computeIfAbsent(issuer, unused -> new AtomicInteger()).incrementAndGet();
    Object answer = answers.get(issuer);
    if (answer instanceof FetchException e) {
      throw e;
    }
    if (answer instanceof byte[] bytes) {
      return bytes;
    }
    throw new FetchException("status 404");
  }

  private IssuerKeys keys() {
    return new IssuerKeys(this::source, clock, IssuerKeys.Settings.DEFAULTS);
  }

  private int fetches(String issuer) {
    AtomicInteger count = fetches.get(issuer);
    return count == null ? 0 : count.get();
  }

  private static P256PublicKey publicKey(TestReports.IssuerKey key) {
    return P256PublicKey.of((ECPublicKey) key.pair().getPublic());
  }

  @Test
  void findsTheEcKeyWithTheExactKidAndCachesIt() {
    answers.put(ISSUER, TestReports.jwksOf(first, second));
    IssuerKeys keys = keys();

    IssuerKeys.Lookup lookup = keys.find(ISSUER, second.kid());
    assertThat(lookup.status()).isEqualTo(Status.FOUND);
    assertThat(lookup.key()).isEqualTo(publicKey(second));

    // AC-20: cached and holding the kid, no network request
    clock.advance(Duration.ofMinutes(9));
    assertThat(keys.find(ISSUER, first.kid()).key()).isEqualTo(publicKey(first));
    assertThat(fetches(ISSUER)).isEqualTo(1);
    // The kid is compared exactly
    assertThat(keys.find(ISSUER, first.kid().toUpperCase(java.util.Locale.ROOT)).status())
        .isEqualTo(Status.UNKNOWN_KID);
  }

  @Test
  void refetchesAfterTenMinutes() {
    answers.put(ISSUER, TestReports.jwksOf(first));
    IssuerKeys keys = keys();
    keys.find(ISSUER, first.kid());

    clock.advance(Duration.ofMinutes(10));
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.FOUND);
    assertThat(fetches(ISSUER)).isEqualTo(2);
  }

  @Test
  void anUnknownKidCausesOneRefetchAtMostEvery30Seconds() {
    answers.put(ISSUER, TestReports.jwksOf(first));
    IssuerKeys keys = keys();
    keys.find(ISSUER, first.kid());

    // EC-3: a rotated key is found by the refetch the new kid causes
    clock.advance(Duration.ofSeconds(31));
    answers.put(ISSUER, TestReports.jwksOf(second));
    assertThat(keys.find(ISSUER, second.kid()).status()).isEqualTo(Status.FOUND);
    assertThat(fetches(ISSUER)).isEqualTo(2);

    // EC-5: random kids within 30 seconds: no further fetch, all unknown
    for (int i = 0; i < 20; i++) {
      assertThat(keys.find(ISSUER, "https://issuer.test/keys/random-" + i).status())
          .isEqualTo(Status.UNKNOWN_KID);
      clock.advance(Duration.ofSeconds(1));
    }
    assertThat(fetches(ISSUER)).isEqualTo(2);
    clock.advance(Duration.ofSeconds(10));
    assertThat(keys.find(ISSUER, "https://issuer.test/keys/random-x").status())
        .isEqualTo(Status.UNKNOWN_KID);
    assertThat(fetches(ISSUER)).isEqualTo(3);
  }

  @Test
  void ignoresRsaAndOtherKeysAndKeysOfOtherCurves() {
    String rsa =
        "{\"kty\":\"RSA\",\"kid\":\"https://issuer.test/keys/rsa\",\"n\":\""
            + TestReports.b64(
                new java.math.BigInteger(2048, new java.util.Random(1)).setBit(2047).toByteArray())
            + "\",\"e\":\"AQAB\"}";
    String oct =
        "{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"kid\":\"https://issuer.test/keys/ed\",\"x\":\"AA\"}";
    answers.put(ISSUER, TestReports.jwks(List.of(rsa, oct, first.jwk())));
    IssuerKeys keys = keys();

    assertThat(keys.find(ISSUER, "https://issuer.test/keys/rsa").status())
        .isEqualTo(Status.UNKNOWN_KID);
    assertThat(keys.find(ISSUER, "https://issuer.test/keys/ed").status())
        .isEqualTo(Status.UNKNOWN_KID);
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.FOUND);
  }

  @Test
  void aDocumentThatIsNoJwksIsUnusable() {
    IssuerKeys keys = keys();
    String[] documents = {
      "[]",
      "{\"keys\":{}}",
      "{\"kid\":\"x\"}",
      "not json",
      "{\"keys\":[" + first.jwk() + "," + first.jwk() + "]}",
      "{\"keys\":[" + first.jwk().replace("}", ",\"d\":\"AAAA\"}") + "]}"
    };
    for (int i = 0; i < documents.length; i++) {
      String issuer = "https://issuer.test/" + i;
      answers.put(issuer, documents[i].getBytes(StandardCharsets.UTF_8));
      IssuerKeys.Lookup lookup = keys.find(issuer, first.kid());
      assertThat(lookup.status()).as(documents[i]).isEqualTo(Status.UNUSABLE);
      assertThat(lookup.cause()).startsWith("not a JWKS");
    }
  }

  @Test
  void permanentAndTemporaryFetchFailuresAreTold() {
    IssuerKeys keys = keys();
    answers.put("https://a.test/", new FetchException("status 404"));
    answers.put("https://b.test/", new FetchException("status 503", true));

    IssuerKeys.Lookup unusable = keys.find("https://a.test/", first.kid());
    assertThat(unusable.status()).isEqualTo(Status.UNUSABLE);
    assertThat(unusable.cause()).isEqualTo("status 404");
    assertThat(keys.find("https://b.test/", first.kid()).status()).isEqualTo(Status.UNAVAILABLE);

    // AC-12: logged with scheme, host and path only
    assertThat(logs.list)
        .extracting(LogEvents::text)
        .contains(
            "jwks.fetch_failed issuer=https://a.test/ temporary=false cause=status 404",
            "jwks.fetch_failed issuer=https://b.test/ temporary=true cause=status 503");
  }

  @Test
  void theLastResultAppliesFor30SecondsThenTheIssuerIsFetchedAgain() {
    answers.put(ISSUER, new FetchException("connection failed", true));
    IssuerKeys keys = keys();
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.UNAVAILABLE);

    answers.put(ISSUER, TestReports.jwksOf(first));
    clock.advance(Duration.ofSeconds(29));
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.UNAVAILABLE);
    assertThat(fetches(ISSUER)).isEqualTo(1);

    clock.advance(Duration.ofSeconds(1));
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.FOUND);
    assertThat(fetches(ISSUER)).isEqualTo(2);
  }

  @Test
  void aFailedRefetchKeepsFreshKeys() {
    answers.put(ISSUER, TestReports.jwksOf(first));
    IssuerKeys keys = keys();
    keys.find(ISSUER, first.kid());

    clock.advance(Duration.ofMinutes(1));
    answers.put(ISSUER, new FetchException("time limit exceeded", true));
    assertThat(keys.find(ISSUER, second.kid()).status()).isEqualTo(Status.UNAVAILABLE);
    assertThat(keys.find(ISSUER, first.kid()).status()).isEqualTo(Status.FOUND);
    assertThat(fetches(ISSUER)).isEqualTo(2);
  }

  @Test
  void dropsTheLeastRecentlyUsedIssuer() {
    IssuerKeys keys =
        new IssuerKeys(
            this::source,
            clock,
            new IssuerKeys.Settings(Duration.ofMinutes(10), 3, Duration.ofSeconds(30)));
    for (int i = 0; i < 3; i++) {
      answers.put("https://i" + i + ".test/", TestReports.jwksOf(first));
      keys.find("https://i" + i + ".test/", first.kid());
    }
    // i0 used again, so i1 is the least recently used one
    keys.find("https://i0.test/", first.kid());
    answers.put("https://i3.test/", TestReports.jwksOf(first));
    keys.find("https://i3.test/", first.kid());
    assertThat(keys.size()).isEqualTo(3);

    keys.find("https://i0.test/", first.kid());
    assertThat(fetches("https://i0.test/")).isEqualTo(1);
    // EC-9: fetched again on its next ingest
    keys.find("https://i1.test/", first.kid());
    assertThat(fetches("https://i1.test/")).isEqualTo(2);
  }

  @Test
  void anOverlongIssuerIsNeitherFetchedNorCached() {
    IssuerKeys keys = keys();
    String issuer = "https://issuer.test/" + "a".repeat(IssuerKeys.MAX_ISSUER_LENGTH);
    IssuerKeys.Lookup lookup = keys.find(issuer, first.kid());
    assertThat(lookup.status()).isEqualTo(Status.UNUSABLE);
    assertThat(fetches(issuer)).isZero();
    assertThat(keys.size()).isZero();
  }

  @Test
  void defaultsAreTenMinutesThousandIssuersThirtySeconds() {
    assertThat(IssuerKeys.Settings.DEFAULTS)
        .isEqualTo(new IssuerKeys.Settings(Duration.ofMinutes(10), 1000, Duration.ofSeconds(30)));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new IssuerKeys.Settings(Duration.ofMinutes(1), 0, Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void concurrentLookupsOfOneIssuerWaitForOneFetch() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger count = new AtomicInteger();
    IssuerKeys keys =
        new IssuerKeys(
            issuer -> {
              count.incrementAndGet();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return TestReports.jwksOf(first);
            },
            clock,
            IssuerKeys.Settings.DEFAULTS);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<IssuerKeys.Lookup>> results = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        results.add(pool.submit(() -> keys.find(ISSUER, first.kid())));
      }
      Thread.sleep(100);
      release.countDown();
      for (Future<IssuerKeys.Lookup> result : results) {
        assertThat(result.get().status()).isEqualTo(Status.FOUND);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(count).hasValue(1);
  }
}
