package org.openfitnessframework.off.catalogue.e2e.perf;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * The test environment of {@code deploy/compose.test.yml} with the overlay {@code
 * deploy/compose.perf.yml}, controlled with the {@code docker} command (Docker Engine on a runner,
 * Docker Desktop on Windows and macOS). Builds the image from the working copy unless {@code
 * PERF_IMAGE} names one (a release passes the tested image by digest).
 */
final class DockerEnvironment implements PerfEnvironment {

  /** The minimum the Docker engine must offer (documented in docs/operations.md, EC-9). */
  static final int MIN_CPUS = 4;

  static final long MIN_MEMORY_BYTES = 7L * 1024 * 1024 * 1024; // "8 GB" as Docker reports it

  static final long MIN_FREE_DISK_BYTES = 40L * 1000 * 1000 * 1000;

  static final String PROJECT = "ofc-perf";

  /** The PostgreSQL image of the test environment, also used to measure Docker's free disk. */
  private static final String POSTGRES_IMAGE = "postgres:19-alpine";

  private final Path root;
  private final Path tlsDir;
  private final @Nullable String givenImage;
  private final boolean keep;
  private String image = "";
  private String machine = "";
  private boolean started;

  DockerEnvironment(Path root, Path workDir) {
    this.root = Objects.requireNonNull(root, "root");
    this.tlsDir = workDir.resolve("tls").toAbsolutePath();
    String given = System.getenv("PERF_IMAGE");
    this.givenImage = given == null || given.isBlank() ? null : given.strip();
    this.keep = "true".equals(System.getenv("PERF_KEEP_ENVIRONMENT"));
  }

  @Override
  public String kind() {
    return checksBudgets() ? "GitHub-hosted runner" : "local (Docker)";
  }

  @Override
  public boolean checksBudgets() {
    return "true".equals(System.getenv("GITHUB_ACTIONS"))
        && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"));
  }

  @Override
  public String machine() {
    return machine;
  }

  @Override
  public String image() {
    return image;
  }

  @Override
  public String baseUrl() {
    return "http://localhost:8080";
  }

  @Override
  public Database database() {
    return new Database("jdbc:postgresql://localhost:5432/ofc", "ofc", "test-only-db-password");
  }

  @Override
  public Path tlsDir() {
    return tlsDir;
  }

  // --- commands ---

  /** Runs a command; its output, or an exception naming it with its output. */
  private String run(Duration timeout, List<String> command)
      throws IOException, InterruptedException {
    ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile());
    builder.redirectErrorStream(true);
    Map<String, String> env = builder.environment();
    env.put("IMAGE", image.isEmpty() ? "unset" : image);
    env.put("OFC_TEST_TLS_DIR", tlsDir.toString());
    env.put("COMPOSE_PROJECT_NAME", PROJECT);
    Process process = builder.start();
    StringBuilder output = new StringBuilder();
    Thread reader =
        new Thread(() -> {
          try (BufferedReader in =
              new BufferedReader(
                  new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
              synchronized (output) {
                output.append(line).append('\n');
              }
            }
          } catch (IOException e) {
            // The process ended
          }
        });
    reader.start();
    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
      process.destroyForcibly();
      throw new IOException(String.join(" ", command) + " did not finish within " + timeout);
    }
    reader.join(5_000);
    String text;
    synchronized (output) {
      text = output.toString().strip();
    }
    if (process.exitValue() != 0) {
      throw new IOException(
          String.join(" ", command) + " failed (exit " + process.exitValue() + "): " + tail(text));
    }
    return text;
  }

  private static String tail(String text) {
    return text.length() <= 3000 ? text : "…" + text.substring(text.length() - 3000);
  }

  private String docker(Duration timeout, String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(args));
    return run(timeout, command);
  }

  private String compose(Duration timeout, String... args)
      throws IOException, InterruptedException {
    List<String> command =
        new ArrayList<>(
            List.of(
                "docker",
                "compose",
                "-p",
                PROJECT,
                "-f",
                "deploy/compose.test.yml",
                "-f",
                "deploy/compose.perf.yml"));
    command.addAll(List.of(args));
    return run(timeout, command);
  }

  private String container(String service) throws IOException, InterruptedException {
    String id = compose(Duration.ofSeconds(30), "ps", "-a", "-q", service);
    if (id.isEmpty() || id.contains("\n")) {
      throw new IOException("expected one container for " + service + ", got: " + id);
    }
    return id;
  }

  // --- start ---

  @Override
  public void start() throws Exception {
    String info;
    try {
      info = docker(Duration.ofSeconds(60), "info", "--format", "{{.NCPU}} {{.MemTotal}}");
    } catch (IOException e) {
      throw new PerfFailure(
          "environment",
          "Docker is not available: start Docker (Docker Desktop on Windows and macOS) and run"
              + " again. "
              + e.getMessage());
    }
    String[] parts = info.strip().split("\\s+", -1);
    int cpus = Integer.parseInt(parts[0]);
    long memory = Long.parseLong(parts[1]);
    docker(Duration.ofMinutes(10), "pull", "-q", POSTGRES_IMAGE);
    String df =
        docker(
            Duration.ofMinutes(1), "run", "--rm", "--entrypoint", "df", POSTGRES_IMAGE, "-Pk", "/");
    String[] lines = df.split("\n", -1);
    long freeDisk = Long.parseLong(lines[lines.length - 1].trim().split("\\s+", -1)[3]) * 1024;
    machine =
        cpus + " CPUs, " + gb(memory) + " memory, " + gb(freeDisk) + " free disk (Docker engine)";
    List<String> missing = new ArrayList<>();
    if (cpus < MIN_CPUS) {
      missing.add(cpus + " CPUs (at least " + MIN_CPUS + ")");
    }
    if (memory < MIN_MEMORY_BYTES) {
      missing.add(gb(memory) + " memory (at least 8 GB)");
    }
    if (freeDisk < MIN_FREE_DISK_BYTES) {
      missing.add(gb(freeDisk) + " free disk (at least 40 GB)");
    }
    if (!missing.isEmpty()) {
      throw new PerfFailure(
          "environment",
          "The Docker engine has less than the minimum resources (docs/operations.md): "
              + String.join(", ", missing)
              + ". Give Docker more resources (Docker Desktop: Settings → Resources) and run again.");
    }
    if (givenImage != null) {
      image = givenImage;
      Progress.log("environment", "image " + image + " (given)");
      try {
        docker(Duration.ofSeconds(30), "image", "inspect", image);
      } catch (IOException e) {
        docker(Duration.ofMinutes(10), "pull", "-q", image);
      }
    } else {
      image = "off-catalogue:perf-local";
      Progress.log("environment", "building the image from the working copy " + root);
      docker(
          Duration.ofMinutes(20),
          "build",
          "-q",
          "-t",
          image,
          "--build-arg",
          "GIT_COMMIT=" + gitCommit(),
          "--build-arg",
          "APP_VERSION=0.0.0-perf",
          ".");
    }
    Files.createDirectories(tlsDir);
    compose(Duration.ofMinutes(2), "down", "-v", "--remove-orphans");
    started = true;
    Progress.log("environment", "starting the test environment");
    compose(Duration.ofMinutes(10), "up", "-d");
    waitHealthy();
  }

  private void waitHealthy() throws Exception {
    String id = container("ofc");
    Instant deadline = Instant.now().plus(Duration.ofMinutes(5));
    while (Instant.now().isBefore(deadline)) {
      String health =
          docker(Duration.ofSeconds(30), "inspect", "--format", "{{.State.Health.Status}}", id);
      if (health.equals("healthy")) {
        return;
      }
      Thread.sleep(1_000);
    }
    throw new PerfFailure("environment", "the OFC did not become healthy within 5 minutes");
  }

  private String gitCommit() {
    try {
      return run(Duration.ofSeconds(30), List.of("git", "rev-parse", "HEAD"));
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      return "unknown";
    }
  }

  static String gb(long bytes) {
    return String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9);
  }

  // --- controls ---

  @Override
  public void restartOfc() throws Exception {
    compose(Duration.ofMinutes(2), "restart", "ofc");
    waitHealthy();
  }

  @Override
  public Memory ofcMemory() throws Exception {
    String status =
        docker(Duration.ofSeconds(30), "exec", container("ofc"), "cat", "/proc/1/status");
    return new Memory(field(status, "VmRSS:"), field(status, "VmHWM:"));
  }

  private static long field(String status, String name) {
    for (String line : status.split("\n", -1)) {
      if (line.startsWith(name)) {
        return Long.parseLong(line.substring(name.length()).replace("kB", "").trim());
      }
    }
    throw new IllegalStateException(name + " not found in /proc/1/status");
  }

  @Override
  public OfcState ofcState() throws Exception {
    String id = container("ofc");
    String state =
        docker(
            Duration.ofSeconds(30),
            "inspect",
            "--format",
            "{{.State.Running}} {{.State.OOMKilled}} {{.State.ExitCode}} {{.State.StartedAt}}",
            id);
    String[] parts = state.split(" ", -1);
    long peak = -1;
    if (parts[0].equals("true")) {
      try {
        peak =
            Long.parseLong(
                docker(Duration.ofSeconds(30), "exec", id, "cat", "/sys/fs/cgroup/memory.peak")
                    .strip());
      } catch (IOException | NumberFormatException e) {
        // cgroup v1 or an older kernel: no peak value
      }
    }
    return new OfcState(
        Boolean.parseBoolean(parts[0]),
        Boolean.parseBoolean(parts[1]),
        parts[3],
        Integer.parseInt(parts[2]),
        peak);
  }

  @Override
  public CommandResult ofc(String... args) throws Exception {
    // In a one-off container of the migrate service (same image, database and store settings), so
    // that the operator command never adds to the OFC container's memory
    List<String> command =
        new ArrayList<>(
            List.of(
                "docker",
                "compose",
                "-p",
                PROJECT,
                "-f",
                "deploy/compose.test.yml",
                "-f",
                "deploy/compose.perf.yml",
                "run",
                "--rm",
                "--no-deps",
                "-T",
                "migrate",
                "ofc"));
    command.addAll(List.of(args));
    try {
      return new CommandResult(0, run(Duration.ofMinutes(3), command));
    } catch (IOException e) {
      return new CommandResult(1, String.valueOf(e.getMessage()));
    }
  }

  @Override
  public void readDatabaseLog(Consumer<String> line) throws Exception {
    List<String> command =
        List.of("docker", "exec", container("db"), "sh", "-c", "cat \"$PGDATA\"/log/*.json");
    Process process =
        new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    try (BufferedReader in =
        new BufferedReader(
            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8), 1 << 20)) {
      String next;
      while ((next = in.readLine()) != null) {
        line.accept(next);
      }
    }
    if (process.waitFor() != 0) {
      throw new IOException("reading the PostgreSQL log failed (exit " + process.exitValue() + ")");
    }
  }

  /** The logs of the test environment, for a failed run. */
  String logs() {
    try {
      return compose(Duration.ofMinutes(1), "logs", "--no-color", "--tail", "100", "ofc", "db");
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      return "(no logs: " + e.getMessage() + ")";
    }
  }

  @Override
  public void stop() throws IOException {
    if (!started) {
      return;
    }
    if (keep) {
      Progress.log("environment", "kept running (PERF_KEEP_ENVIRONMENT=true)");
      return;
    }
    try {
      compose(Duration.ofMinutes(3), "down", "-v", "--remove-orphans");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while stopping the test environment", e);
    }
  }
}
