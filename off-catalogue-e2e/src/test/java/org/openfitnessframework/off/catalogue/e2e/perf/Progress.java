package org.openfitnessframework.off.catalogue.e2e.perf;

import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** Progress lines of a run on standard output, with the time and the step. */
final class Progress {

  private static final PrintStream OUT = System.out;

  @SuppressWarnings("TimeInStaticInitializer") // the start of the run, on purpose
  private static final Instant STARTED = Instant.now();

  private Progress() {}

  static synchronized void log(String step, String message) {
    OUT.println(
        "[perf "
            + LocalTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
            + " +"
            + Duration.between(STARTED, Instant.now()).toSeconds()
            + "s] "
            + step
            + ": "
            + message);
    OUT.flush();
  }

  static long seconds(Instant since) {
    return Duration.between(since, Instant.now()).toSeconds();
  }
}
