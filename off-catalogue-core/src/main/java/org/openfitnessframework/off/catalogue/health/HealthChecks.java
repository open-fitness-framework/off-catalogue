package org.openfitnessframework.off.catalogue.health;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the health checks: every component on its own virtual thread, all in parallel, each with a
 * time limit counted from the start of its run. A component has at most one run at a time:
 * concurrent callers wait for the running one, and a run that hangs is not started again until it
 * ends (callers get {@code timeout} at once meanwhile). Results are kept for a short time, so that
 * many probes cause one check per component.
 */
public final class HealthChecks implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(HealthChecks.class);

  /** Time limit of one component's check. */
  public static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** How long a result is reused. */
  public static final Duration CACHE_FOR = Duration.ofSeconds(2);

  private record Run(CompletableFuture<ComponentResult> result, long startedAt) {}

  /** The state of one component; guarded by its own monitor. */
  private static final class Slot {
    final HealthCheck check;
    @Nullable Run running;
    @Nullable ComponentResult last;
    long lastAt;
    boolean reportedUp = true;

    Slot(HealthCheck check) {
      this.check = check;
    }
  }

  private final List<Slot> slots;
  private final long timeoutNanos;
  private final long cacheNanos;
  private final LongSupplier nanoTime;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  /**
   * Creates the runner with the standard time limit and cache time.
   *
   * @param checks the configured components, names unique
   */
  public HealthChecks(List<HealthCheck> checks) {
    this(checks, TIMEOUT, CACHE_FOR, System::nanoTime);
  }

  /**
   * Creates the runner.
   *
   * @param checks the configured components, names unique
   * @param timeout time limit of one check
   * @param cacheFor how long a result is reused
   * @param nanoTime the monotonic clock in nanoseconds
   */
  public HealthChecks(
      List<HealthCheck> checks, Duration timeout, Duration cacheFor, LongSupplier nanoTime) {
    Set<String> names = new HashSet<>();
    List<Slot> created = new ArrayList<>();
    for (HealthCheck check : checks) {
      if (!names.add(check.name())) {
        throw new IllegalArgumentException("Duplicate health component " + check.name());
      }
      created.add(new Slot(check));
    }
    this.slots = List.copyOf(created);
    this.timeoutNanos = timeout.toNanos();
    this.cacheNanos = cacheFor.toNanos();
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
  }

  /**
   * Checks every component.
   *
   * @return one result per component
   */
  public HealthReport checkAll() {
    return run(false);
  }

  /**
   * Checks the critical components only, for {@code /readyz}.
   *
   * @return one result per critical component
   */
  public HealthReport checkCritical() {
    return run(true);
  }

  private HealthReport run(boolean criticalOnly) {
    List<Slot> selected = new ArrayList<>();
    List<Run> runs = new ArrayList<>();
    for (Slot slot : slots) {
      if (!criticalOnly || slot.check.critical()) {
        selected.add(slot);
        runs.add(current(slot));
      }
    }
    List<ComponentResult> results = new ArrayList<>();
    for (int i = 0; i < selected.size(); i++) {
      results.add(await(selected.get(i), runs.get(i)));
    }
    return new HealthReport(results);
  }

  /** The cached result, the running check, or a new run. */
  private Run current(Slot slot) {
    synchronized (slot) {
      long now = nanoTime.getAsLong();
      ComponentResult last = slot.last;
      if (last != null && now - slot.lastAt < cacheNanos) {
        return new Run(CompletableFuture.completedFuture(last), now);
      }
      Run running = slot.running;
      if (running != null) {
        return running;
      }
      CompletableFuture<ComponentResult> future = new CompletableFuture<>();
      Run started = new Run(future, now);
      slot.running = started;
      executor.execute(() -> {
        ComponentResult result = execute(slot.check, started.startedAt());
        synchronized (slot) {
          slot.running = null;
          slot.last = result;
          slot.lastAt = nanoTime.getAsLong();
          report(slot, result);
        }
        future.complete(result);
      });
      return started;
    }
  }

  private ComponentResult execute(HealthCheck check, long startedAt) {
    ComponentResult result;
    try {
      check.check();
      long elapsed = nanoTime.getAsLong() - startedAt;
      result =
          elapsed > timeoutNanos
              ? ComponentResult.down(check, ComponentResult.TIMEOUT)
              : ComponentResult.up(check, TimeUnit.NANOSECONDS.toMillis(elapsed));
    } catch (ComponentDownException e) {
      result = ComponentResult.down(check, e.error());
    } catch (RuntimeException e) {
      // The class only: messages may carry host names or SQL
      result = ComponentResult.down(check, "check failed (" + e.getClass().getSimpleName() + ")");
    }
    return result;
  }

  private ComponentResult await(Slot slot, Run run) {
    long remaining = run.startedAt() + timeoutNanos - nanoTime.getAsLong();
    try {
      return run.result().get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      ComponentResult timeout = ComponentResult.down(slot.check, ComponentResult.TIMEOUT);
      synchronized (slot) {
        report(slot, timeout);
      }
      return timeout;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return ComponentResult.down(slot.check, "interrupted");
    } catch (ExecutionException e) {
      // execute() catches everything; kept for completeness
      return ComponentResult.down(slot.check, "check failed");
    }
  }

  /** Logs a change between up and down once. Caller holds the slot's monitor. */
  private static void report(Slot slot, ComponentResult result) {
    if (result.up() == slot.reportedUp) {
      return;
    }
    slot.reportedUp = result.up();
    if (result.up()) {
      LOG.atInfo().setMessage("health.component_up").addKeyValue("component", result.name()).log();
    } else {
      LOG.atWarn()
          .setMessage("health.component_down")
          .addKeyValue("component", result.name())
          .addKeyValue("critical", result.critical())
          .addKeyValue("cause", result.error())
          .log();
    }
  }

  /** Stops the threads of running checks. */
  @Override
  public void close() {
    executor.shutdownNow();
  }
}
