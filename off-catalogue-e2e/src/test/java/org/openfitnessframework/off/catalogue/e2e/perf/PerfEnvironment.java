package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * The test environment a run measures: the OFC image with PostgreSQL and MinIO, limited to 512 MB,
 * and the controls the run needs (restart, memory, operator commands, the database log).
 */
interface PerfEnvironment {

  /** Where the run happens, e.g. "GitHub-hosted runner" or "local (Docker)". */
  String kind();

  /** True only on a GitHub-hosted runner: only there are latencies checked against budgets. */
  boolean checksBudgets();

  /** The CPUs and memory of the machine (or the Docker engine), for the summary. */
  String machine();

  /** The image under test. */
  String image();

  /**
   * Checks the machine (EC-9), builds or takes the image and starts the test environment with the
   * OFC running.
   */
  void start() throws Exception;

  /** The OFC as the run reaches it: over the published port. */
  String baseUrl();

  Database database();

  /** The directory of the throwaway test TLS material and health token. */
  Path tlsDir();

  /** Restarts the OFC and waits until its liveness check passes. */
  void restartOfc() throws Exception;

  /** The memory of the OFC process. */
  record Memory(long rssKb, long peakRssKb) {}

  Memory ofcMemory() throws Exception;

  /** The state of the OFC container. */
  record OfcState(
      boolean running, boolean oomKilled, String startedAt, int exitCode, long peakMemoryBytes) {}

  OfcState ofcState() throws Exception;

  /** The exit code and output of an operator command. */
  record CommandResult(int exitCode, String output) {}

  /** Runs {@code ofc <args>} against the test environment's database and store. */
  CommandResult ofc(String... args) throws Exception;

  /** Streams PostgreSQL's log (JSON lines). */
  void readDatabaseLog(Consumer<String> line) throws Exception;

  /** Stops the test environment and removes its data. */
  void stop() throws java.io.IOException;
}
