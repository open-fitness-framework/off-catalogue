package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.server.Http;
import picocli.CommandLine;

/** PROJ-13 AC-6, AC-11, AC-12, AC-15, EC-6: log level and management port of {@code ofc serve}. */
class MetricsServeTest {

  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  @TempDir Path tmp;

  private List<String> args(String... more) {
    List<String> all =
        new ArrayList<>(
            List.of(
                "--port",
                "0",
                "--host",
                "127.0.0.1",
                // The pool connects on demand: no database needed for these tests
                "--database-url",
                "jdbc:postgresql://127.0.0.1:1/ofc",
                "--blob-store",
                "file",
                "--blob-dir",
                tmp.resolve("blobs").toString()));
    if (List.of(more).contains("--port")) {
      all.subList(0, 2).clear();
    }
    all.addAll(List.of(more));
    return all;
  }

  private ServeCommand serve(Map<String, String> environment, String... more) {
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve).parseArgs(args(more).toArray(String[]::new));
    serve.environment = environment;
    return serve;
  }

  private static int freePort() throws Exception {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static HttpResponse<String> scrape(int port) throws Exception {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/metrics")).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void withoutTheSwitchNoManagementPortIsOpenedOrTouched() throws Exception {
    try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      int port = taken.getLocalPort();
      for (String enabled : new String[] {"false", "yes", "1", ""}) {
        ServeCommand serve =
            serve(Map.of(), "--metrics-enabled", enabled, "--metrics-port", Integer.toString(port));
        try (ServeCommand.Running running = serve.start()) {
          assertThat(running.metrics()).isNull();
          assertThat(Http.get(running.app().port(), "/metrics").statusCode()).isEqualTo(404);
        }
      }
    }
  }

  @Test
  void withTheSwitchMetricsAreServedOnTheManagementPortOnly() throws Exception {
    int port = freePort();
    ServeCommand serve =
        serve(
            Map.of("OFC_VERSION", "1.2.3", "OFC_GIT_COMMIT", "abc1234"),
            "--metrics-enabled",
            "true",
            "--metrics-port",
            Integer.toString(port));
    try (ServeCommand.Running running = serve.start()) {
      assertThat(running.metrics()).isNotNull();
      HttpResponse<String> metrics = scrape(port);
      assertThat(metrics.statusCode()).isEqualTo(200);
      assertThat(metrics.body())
          .contains("ofc_build_info{commit=\"abc1234\",version=\"1.2.3\"} 1")
          .contains("ofc_db_pool_connections{state=\"active\"}")
          .contains("ofc_db_pool_connections{state=\"idle\"}")
          .contains("ofc_db_pool_connections{state=\"pending\"}")
          .contains("process_resident_memory_bytes")
          .contains("jvm_memory_used_bytes")
          .contains("jvm_threads_current");
      assertThat(Http.get(running.app().port(), "/metrics").statusCode()).isEqualTo(404);
    }
    // Closed with the server
    assertThatThrownBy(() -> scrape(port)).isInstanceOf(java.io.IOException.class);
  }

  @Test
  void aManagementPortInUseStopsTheStartAndNamesThePort() throws Exception {
    try (ServerSocket taken =
        new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      String port = Integer.toString(taken.getLocalPort());
      StringWriter err = new StringWriter();
      List<String> all = new ArrayList<>(List.of("serve"));
      all.addAll(args("--metrics-enabled", "true", "--metrics-port", port));

      int exit =
          Ofc.commandLine(new PrintWriter(new StringWriter()), new PrintWriter(err))
              .execute(all.toArray(String[]::new));

      assertThat(exit).isEqualTo(Ofc.EXIT_USAGE);
      assertThat(err.toString()).contains("management port " + port).contains("OFC_METRICS_PORT");
    }
  }

  @Test
  void invalidManagementPortsAreUsageErrors() throws Exception {
    int api = freePort();
    for (String[] bad :
        new String[][] {
          {"--port", Integer.toString(api), "--metrics-port", Integer.toString(api)},
          {"--metrics-port", "0"},
          {"--metrics-port", "65536"},
          {"--metrics-port", "http"}
        }) {
      List<String> more = new ArrayList<>(List.of("--metrics-enabled", "true"));
      more.addAll(List.of(bad));
      ServeCommand serve = serve(Map.of(), more.toArray(String[]::new));
      assertThatThrownBy(serve::start)
          .isInstanceOf(CommandLine.ParameterException.class)
          .hasMessageContaining("OFC_METRICS_PORT");
    }
  }

  @Test
  void anInvalidLogLevelExitsWithCodeTwo() throws Exception {
    ServeCommand serve = serve(Map.of("OFC_LOG_LEVEL", "LOUD"));
    assertThatThrownBy(serve::start)
        .isInstanceOf(CommandLine.ParameterException.class)
        .hasMessageContaining("OFC_LOG_LEVEL");
    ServeCommand debug = serve(Map.of("OFC_LOG_LEVEL", "DEBUG"));
    try (ServeCommand.Running running = debug.start()) {
      assertThat(running.app().port()).isPositive();
    } finally {
      org.openfitnessframework.off.catalogue.server.logging.LogSettings.apply(
          ch.qos.logback.classic.Level.INFO);
    }
    assertThat(Files.exists(tmp)).isTrue();
  }
}
