package org.openfitnessframework.off.catalogue.e2e;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Controls the containers of the compose test environment with the runner's docker command. */
final class Docker {

  private Docker() {}

  static String run(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add("docker");
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (!process.waitFor(120, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IOException("docker " + String.join(" ", args) + " timed out");
    }
    if (process.exitValue() != 0) {
      throw new IOException("docker " + String.join(" ", args) + " failed: " + output);
    }
    return output.trim();
  }

  /** The exit code and the output (stdout and stderr) of a command. */
  record Result(int exitCode, String output) {}

  /** Runs a command in a running container and returns its exit code and output. */
  static Result exec(String container, String... command) throws IOException, InterruptedException {
    List<String> all = new ArrayList<>(List.of("docker", "exec", container));
    all.addAll(List.of(command));
    Process process = new ProcessBuilder(all).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (!process.waitFor(180, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IOException("docker exec timed out");
    }
    return new Result(process.exitValue(), output);
  }

  /** The container id of a compose service, found by its label. */
  static String container(String service) throws IOException, InterruptedException {
    List<String> filter = new ArrayList<>(List.of("ps", "-aq", "--filter"));
    filter.add("label=com.docker.compose.service=" + service);
    String project = System.getenv("COMPOSE_PROJECT_NAME");
    filter.add("--filter");
    filter.add("label=com.docker.compose.project=" + (project == null ? "factory-test" : project));
    String ids = run(filter.toArray(String[]::new));
    if (ids.isEmpty() || ids.contains("\n")) {
      throw new IOException("Expected one container for service " + service + ", got: " + ids);
    }
    return ids;
  }

  static String inspect(String container, String format) throws IOException, InterruptedException {
    return run("inspect", "--format", format, container);
  }
}
