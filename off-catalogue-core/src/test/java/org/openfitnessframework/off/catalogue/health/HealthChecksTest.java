package org.openfitnessframework.off.catalogue.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.health.HealthReport.Status;
import org.slf4j.LoggerFactory;

class HealthChecksTest {

  /** A check whose outcome the test sets; counts its runs and can block. */
  static class Scripted implements HealthCheck {
    final String name;
    final boolean critical;
    final AtomicInteger runs = new AtomicInteger();
    final AtomicReference<@Nullable String> error = new AtomicReference<>();
    volatile @Nullable CountDownLatch block;
    volatile @Nullable RuntimeException unexpected;

    Scripted(String name, boolean critical) {
      this.name = name;
      this.critical = critical;
    }

    @Override
    public String name() {
      return name;
    }

    @Override
    public boolean critical() {
      return critical;
    }

    @Override
    public void check() throws ComponentDownException {
      runs.incrementAndGet();
      CountDownLatch latch = block;
      if (latch != null) {
        try {
          latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      RuntimeException failure = unexpected;
      if (failure != null) {
        throw failure;
      }
      String cause = error.get();
      if (cause != null) {
        throw new ComponentDownException(cause);
      }
    }
  }

  private final Scripted db = new Scripted("db", true);
  private final Scripted storage = new Scripted("storage", true);
  private final Scripted jwks = new Scripted("gateway-jwks", false);
  private HealthChecks checks;
  private ListAppender<ILoggingEvent> logs;

  @BeforeEach
  void setUp() {
    checks =
        new HealthChecks(
            List.of(db, storage, jwks), Duration.ofMillis(300), Duration.ZERO, System::nanoTime);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(HealthChecks.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(HealthChecks.class)).detachAppender(logs);
    for (Scripted check : List.of(db, storage, jwks)) {
      CountDownLatch latch = check.block;
      if (latch != null) {
        latch.countDown();
      }
    }
    checks.close();
  }

  private static ComponentResult result(HealthReport report, String name) {
    return report.components().stream()
        .filter(c -> c.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void allUpGivesUpWithALatencyPerComponent() {
    HealthReport report = checks.checkAll();

    assertThat(report.status()).isEqualTo(Status.UP);
    assertThat(report.components())
        .extracting(ComponentResult::name)
        .containsExactly("db", "storage", "gateway-jwks");
    assertThat(report.components())
        .allSatisfy(c -> {
          assertThat(c.up()).isTrue();
          assertThat(c.latencyMs()).isNotNull().isNotNegative();
          assertThat(c.error()).isNull();
        });
    assertThat(result(report, "gateway-jwks").critical()).isFalse();
    assertThat(result(report, "db").critical()).isTrue();
  }

  @Test
  void aCriticalComponentDownGivesDown() {
    storage.error.set("S3 error AccessDenied (HTTP 403)");

    HealthReport report = checks.checkAll();

    assertThat(report.status()).isEqualTo(Status.DOWN);
    ComponentResult down = result(report, "storage");
    assertThat(down.up()).isFalse();
    assertThat(down.error()).isEqualTo("S3 error AccessDenied (HTTP 403)");
    assertThat(down.latencyMs()).isNull();
  }

  @Test
  void onlyANonCriticalComponentDownGivesDegraded() {
    jwks.error.set("no copy");

    assertThat(checks.checkAll().status()).isEqualTo(Status.DEGRADED);
    assertThat(checks.checkCritical().status()).isEqualTo(Status.UP);
  }

  @Test
  void criticalOnlyChecksNothingElse() {
    HealthReport report = checks.checkCritical();

    assertThat(report.components())
        .extracting(ComponentResult::name)
        .containsExactly("db", "storage");
    assertThat(jwks.runs).hasValue(0);
  }

  @Test
  void anUnexpectedFailureIsDownWithTheClassNameOnly() {
    db.unexpected = new IllegalStateException("jdbc:postgresql://secret-host/ofc");

    ComponentResult result = result(checks.checkAll(), "db");

    assertThat(result.up()).isFalse();
    assertThat(result.error()).isEqualTo("check failed (IllegalStateException)");
  }

  @Test
  void aHangingComponentTimesOutWithinTheLimitAndIsNotStartedAgain() {
    db.block = new CountDownLatch(1);

    long start = System.nanoTime();
    HealthReport first = checks.checkAll();
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(took).isLessThan(Duration.ofMillis(1_500));
    assertThat(first.status()).isEqualTo(Status.DOWN);
    assertThat(result(first, "db").error()).isEqualTo(ComponentResult.TIMEOUT);
    assertThat(result(first, "storage").up()).isTrue();

    // Still hanging: answered at once, without a second run
    long again = System.nanoTime();
    assertThat(result(checks.checkAll(), "db").error()).isEqualTo(ComponentResult.TIMEOUT);
    assertThat(Duration.ofNanos(System.nanoTime() - again)).isLessThan(Duration.ofMillis(200));
    assertThat(db.runs).hasValue(1);

    // Ends late: counted as a timeout, then checked afresh
    CountDownLatch blocked = db.block;
    db.block = null;
    if (blocked != null) {
      blocked.countDown();
    }
    waitUntil(() -> checks.checkAll().components().get(0).up());
    assertThat(db.runs.get()).isGreaterThanOrEqualTo(2);
  }

  @Test
  void aCheckThatSucceedsAfterTheLimitCountsAsTimeout() {
    AtomicLong now = new AtomicLong();
    Scripted slow =
        new Scripted("slow", true) {
          @Override
          public void check() {
            now.addAndGet(Duration.ofSeconds(4).toNanos());
          }
        };
    try (HealthChecks fake =
        new HealthChecks(List.of(slow), Duration.ofSeconds(3), Duration.ZERO, now::get)) {
      ComponentResult result = fake.checkAll().components().get(0);
      assertThat(result.up()).isFalse();
      assertThat(result.error()).isEqualTo(ComponentResult.TIMEOUT);
    }
  }

  @Test
  void concurrentRequestsShareOneRunPerComponent() throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    db.block = latch;
    try (HealthChecks slowChecks =
        new HealthChecks(List.of(db), Duration.ofSeconds(5), Duration.ZERO, System::nanoTime)) {
      ExecutorService pool = Executors.newFixedThreadPool(20);
      try {
        List<Future<HealthReport>> futures = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
          futures.add(pool.submit(slowChecks::checkAll));
        }
        Thread.sleep(200);
        latch.countDown();
        for (Future<HealthReport> future : futures) {
          assertThat(future.get(5, TimeUnit.SECONDS).status()).isEqualTo(Status.UP);
        }
      } finally {
        pool.shutdown();
      }
      assertThat(db.runs).hasValue(1);
    }
  }

  @Test
  void resultsAreReusedForTheCacheTime() {
    AtomicLong now = new AtomicLong();
    try (HealthChecks cached =
        new HealthChecks(List.of(db), Duration.ofSeconds(3), Duration.ofSeconds(2), now::get)) {
      cached.checkAll();
      cached.checkAll();
      assertThat(db.runs).hasValue(1);

      now.addAndGet(Duration.ofSeconds(2).toNanos());
      cached.checkAll();
      assertThat(db.runs).hasValue(2);
    }
  }

  @Test
  void logsAChangeBetweenUpAndDownOnce() {
    storage.error.set("S3 not reachable or no answer in time (ConnectException)");
    checks.checkAll();
    checks.checkAll();
    storage.error.set(null);
    checks.checkAll();
    checks.checkAll();

    assertThat(logs.list)
        .extracting(LogEvents::text)
        .containsExactly(
            "health.component_down component=storage critical=true"
                + " cause=S3 not reachable or no answer in time (ConnectException)",
            "health.component_up component=storage");
  }

  @Test
  void refusesDuplicateNames() {
    assertThatThrownBy(() -> new HealthChecks(List.of(db, new Scripted("db", false))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aResultHasEitherALatencyOrAnError() {
    assertThatThrownBy(() -> new ComponentResult("db", true, true, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ComponentResult("db", true, false, 1L, "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ComponentResult("db", true, false, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new ComponentDownException("x").error()).isEqualTo("x");
  }

  private static void waitUntil(java.util.function.BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not reached");
      }
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
  }
}
