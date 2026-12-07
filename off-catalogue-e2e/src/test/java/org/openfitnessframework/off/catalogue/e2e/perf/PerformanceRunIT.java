package org.openfitnessframework.off.catalogue.e2e.perf;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * PROJ-10: the 1M performance run. Started by the Maven profile {@code performance} (see
 * docs/operations.md, "Performance run"), on GitHub by {@code .github/workflows/performance.yml}
 * and locally with the same command. Writes {@code target/perf/summary.md} and {@code summary.json}
 * and fails if the run fails.
 */
class PerformanceRunIT {

  @Test
  void theOfcMeetsItsPlansBudgetsAndMemoryLimitsAtOneMillionReports() throws Exception {
    Path module = Path.of("").toAbsolutePath();
    Path root = java.util.Objects.requireNonNull(module.getParent(), "repository root");
    Path out = module.resolve("target").resolve("perf");
    PerfEnvironment env = environment(root, out);
    PerfConfig config = PerfConfig.full();
    // Only for developing the run itself: a smaller data set, which never counts as a check
    String slots = System.getProperty("perf.slots");
    boolean reduced = slots != null && !slots.isBlank();
    if (reduced) {
      PerfConfig f = config;
      int n = Integer.parseInt(slots);
      config =
          new PerfConfig(
              f.seed(),
              n,
              f.issuers(),
              f.skew(),
              f.definitions(),
              f.profiles(),
              f.purposes(),
              f.assets(),
              f.snapshotsPerAsset(),
              Math.min(f.bigSnapshotSlots(), n / 10),
              f.deleteEvery());
    }
    RunResult result = new PerformanceRun(env, config, out).run();
    if (reduced) {
      result.fail("reduced data set (perf.slots=" + slots + "): not a check of PROJ-10");
      Summary.write(result, out);
    }
    assertThat(result.failures)
        .as("The performance run failed; see %s", out.resolve("summary.md"))
        .isEmpty();
  }

  /** The Docker test environment, or for developing the run another implementation by name. */
  private static PerfEnvironment environment(Path root, Path out) throws Exception {
    String name = System.getProperty("perf.environment");
    if (name == null || name.isBlank()) {
      return new DockerEnvironment(root, out);
    }
    return Class.forName(name)
        .asSubclass(PerfEnvironment.class)
        .getDeclaredConstructor(Path.class, Path.class)
        .newInstance(root, out);
  }
}
