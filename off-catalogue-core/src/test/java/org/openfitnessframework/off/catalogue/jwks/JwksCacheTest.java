package org.openfitnessframework.off.catalogue.jwks;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.jwks.JwksCache.Status;
import org.slf4j.LoggerFactory;

class JwksCacheTest {

  /** A clock the test moves by hand. */
  static final class MutableClock extends Clock {
    private Instant now = Instant.parse("2026-12-06T12:00:00Z");

    void advance(Duration duration) {
      now = now.plus(duration);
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
    public Instant instant() {
      return now;
    }
  }

  private static KeyPair first;
  private static KeyPair second;

  private final MutableClock clock = new MutableClock();
  private final AtomicInteger fetches = new AtomicInteger();
  private final AtomicReference<String> document = new AtomicReference<>();
  private final AtomicReference<@Nullable String> failure = new AtomicReference<>();
  private JwksCache cache;
  private ListAppender<ILoggingEvent> logs;

  @BeforeAll
  static void keys() throws Exception {
    first = TestJwks.ec();
    second = TestJwks.ec();
  }

  @BeforeEach
  void setUp() {
    document.set(TestJwks.set(TestJwks.ecJwk((ECPublicKey) first.getPublic(), "k1")));
    cache =
        new JwksCache(
            () -> {
              fetches.incrementAndGet();
              String cause = failure.get();
              if (cause != null) {
                throw new FetchException(cause);
              }
              return document.get().getBytes(StandardCharsets.UTF_8);
            },
            "https://gateway.example/jwks.json",
            "gateway",
            clock,
            JwksCache.Settings.withMaxAge(Duration.ofHours(1)));
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(JwksCache.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    cache.close();
    ((Logger) LoggerFactory.getLogger(JwksCache.class)).detachAppender(logs);
  }

  @Test
  void findsKeysOfTheCachedCopy() {
    assertThat(cache.refresh()).isTrue();

    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.FOUND);
    assertThat(cache.find("k1", JwkSet.ES256).keys()).containsExactly(first.getPublic());
    assertThat(fetches).hasValue(1);
  }

  @Test
  void anUnknownKidRefetchesAtMostEvery30Seconds() {
    cache.refresh();
    document.set(
        TestJwks.set(
            TestJwks.ecJwk((ECPublicKey) first.getPublic(), "k1"),
            TestJwks.ecJwk((ECPublicKey) second.getPublic(), "k2")));

    // Key rotation: the new kid triggers a refetch and is found at once (EC-4)
    assertThat(cache.find("k2", JwkSet.ES256).status()).isEqualTo(Status.FOUND);
    assertThat(fetches).hasValue(2);
    // The old kid keeps working while it is in the JWKS
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.FOUND);

    // Random kids: one refetch per 30 seconds at most (EC-5)
    for (int i = 0; i < 20; i++) {
      assertThat(cache.find("random-" + i, JwkSet.ES256).status()).isEqualTo(Status.UNKNOWN_KID);
    }
    assertThat(fetches).hasValue(2);
    clock.advance(Duration.ofSeconds(30));
    assertThat(cache.find("random-x", JwkSet.ES256).status()).isEqualTo(Status.UNKNOWN_KID);
    assertThat(fetches).hasValue(3);
  }

  @Test
  void keepsTheLastCopyUntilItsMaxAge() {
    cache.refresh();
    failure.set("status 500");
    clock.advance(Duration.ofMinutes(59));

    assertThat(cache.refresh()).isFalse();
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.FOUND);
    assertThat(cache.hasUsableCopy()).isTrue();

    clock.advance(Duration.ofMinutes(1));
    assertThat(cache.hasUsableCopy()).isFalse();
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.UNAVAILABLE);
    assertThat(logs.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .contains(
            "gateway.jwks_fetch_failed url=https://gateway.example/jwks.json cause=\"status 500\"");
  }

  @Test
  void withoutACopyALookupTriesOneFetch() {
    failure.set("connection failed");

    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.UNAVAILABLE);
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.UNAVAILABLE);
    assertThat(fetches).hasValue(1);

    failure.set(null);
    clock.advance(Duration.ofSeconds(30));
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.FOUND);
  }

  @Test
  void anInvalidJwksIsRefusedAndTheOldCopyKept() {
    cache.refresh();
    document.set("{\"keys\":[{\"kty\":\"EC\",\"d\":\"AAAA\"}]}");

    assertThat(cache.refresh()).isFalse();
    assertThat(cache.find("k1", JwkSet.ES256).status()).isEqualTo(Status.FOUND);
    assertThat(logs.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .contains(
            "gateway.jwks_refused url=https://gateway.example/jwks.json cause=\"private key"
                + " member\"");
  }

  @Test
  void fetchesInTheBackgroundWithoutBlockingTheStart() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch fetched = new CountDownLatch(1);
    JwksCache slow =
        new JwksCache(
            () -> {
              try {
                release.await(5, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              fetched.countDown();
              return document.get().getBytes(StandardCharsets.UTF_8);
            },
            "https://gateway.example/jwks.json",
            "gateway",
            clock,
            JwksCache.Settings.withMaxAge(Duration.ofHours(1)));
    try {
      slow.start();
      slow.start();
      assertThat(slow.hasUsableCopy()).isFalse();
      release.countDown();
      assertThat(fetched.await(5, TimeUnit.SECONDS)).isTrue();
      for (int i = 0; i < 50 && !slow.hasUsableCopy(); i++) {
        Thread.sleep(20);
      }
      assertThat(slow.hasUsableCopy()).isTrue();
    } finally {
      slow.close();
    }
  }

  @Test
  void aBackgroundFailureIsRetried() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch twice = new CountDownLatch(2);
    JwksCache retrying =
        new JwksCache(
            () -> {
              twice.countDown();
              if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("boom");
              }
              return document.get().getBytes(StandardCharsets.UTF_8);
            },
            "https://gateway.example/jwks.json",
            "gateway",
            clock,
            new JwksCache.Settings(
                Duration.ofHours(1),
                Duration.ofMinutes(5),
                Duration.ofMillis(10),
                Duration.ofSeconds(30)));
    try {
      retrying.start();
      assertThat(twice.await(5, TimeUnit.SECONDS)).isTrue();
      for (int i = 0; i < 50 && !retrying.hasUsableCopy(); i++) {
        Thread.sleep(20);
      }
      assertThat(retrying.hasUsableCopy()).isTrue();
    } finally {
      retrying.close();
    }
  }
}
