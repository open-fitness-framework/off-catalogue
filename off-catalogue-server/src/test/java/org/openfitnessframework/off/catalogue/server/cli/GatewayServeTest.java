package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.fetch.TestTls;
import org.openfitnessframework.off.catalogue.server.Http;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

/** AC-1 to AC-3 and AC-8: the gateway settings of {@code ofc serve}. */
class GatewayServeTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @TempDir Path tmp;

  private ListAppender<ILoggingEvent> logs;

  @BeforeEach
  void attach() {
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(GatewayOptions.class)).addAppender(logs);
  }

  @AfterEach
  void detach() {
    ((Logger) LoggerFactory.getLogger(GatewayOptions.class)).detachAppender(logs);
  }

  private ServeCommand serve(String... args) {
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
    all.addAll(List.of(args));
    Path tokenFile = tmp.resolve("health-token");
    try {
      java.nio.file.Files.writeString(tokenFile, healthToken);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    all.add("--health-token-file");
    all.add(tokenFile.toString());
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve).parseArgs(all.toArray(String[]::new));
    return serve;
  }

  private static void assertUsageError(ServeCommand serve, String... messages) {
    assertThatThrownBy(serve::start)
        .isInstanceOf(CommandLine.ParameterException.class)
        .hasMessageContainingAll(messages);
  }

  private List<String> events() {
    return logs.list.stream().map(LogEvents::text).toList();
  }

  @Test
  void partialGatewaySettingsAreAUsageError() {
    assertUsageError(
        serve("--gateway-issuer", "https://gw/"), "OFC_GATEWAY_AUDIENCE, OFC_GATEWAY_JWKS_URL");
    assertUsageError(
        serve("--gateway-issuer", "https://gw/", "--gateway-audience", "ofc"),
        "Missing: OFC_GATEWAY_JWKS_URL");
    assertUsageError(
        serve("--gateway-jwks-url", "https://gw/jwks", "--gateway-audience", "ofc"),
        "Missing: OFC_GATEWAY_ISSUER");
  }

  @Test
  void anInvalidJwksUrlIsAUsageError() {
    String[] base = {"--gateway-issuer", "https://gw/", "--gateway-audience", "ofc"};
    for (String url :
        new String[] {
          "jwks.json", "ftp://gw/jwks", "http://gw/jwks", "https://user@gw/jwks", "::"
        }) {
      List<String> args = new ArrayList<>(List.of(base));
      args.addAll(List.of("--gateway-jwks-url", url));
      assertUsageError(serve(args.toArray(String[]::new)), "OFC_GATEWAY_JWKS_URL");
    }
  }

  @Test
  void invalidFetchSettingsAreUsageErrors() {
    assertUsageError(serve("--fetch-allowed-hosts", "http://x"), "OFC_FETCH_ALLOWED_HOSTS");
    assertUsageError(serve("--fetch-max-bytes", "0"), "OFC_FETCH_MAX_BYTES");
    assertUsageError(serve("--fetch-timeout", "soon"), "OFC_FETCH_TIMEOUT");
    assertUsageError(
        serve(
            "--gateway-issuer",
            "https://gw/",
            "--gateway-audience",
            "ofc",
            "--gateway-jwks-url",
            "https://gw/jwks",
            "--gateway-jwks-max-age",
            "-1"),
        "OFC_GATEWAY_JWKS_MAX_AGE");
  }

  @Test
  void anUnusableCaFileIsAUsageError() throws Exception {
    assertUsageError(
        serve("--fetch-ca-file", tmp.resolve("missing.pem").toString()),
        "Invalid OFC_FETCH_CA_FILE: the file cannot be read");
    Path empty = java.nio.file.Files.writeString(tmp.resolve("empty.pem"), "no certificate\n");
    assertUsageError(
        serve("--fetch-ca-file", empty.toString()),
        "Invalid OFC_FETCH_CA_FILE: the file contains no PEM certificate");
    TestTls tls = TestTls.generate(tmp, "localhost");
    String keyBlock =
        "-----BEGIN " + "EC PRIVATE KEY-----\nAAAA\n-----END " + "EC PRIVATE KEY-----\n";
    Path withKey =
        java.nio.file.Files.writeString(
            tmp.resolve("with-key.pem"),
            java.nio.file.Files.readString(tls.certificatePem()) + keyBlock);
    assertUsageError(
        serve("--fetch-ca-file", withKey.toString()),
        "Invalid OFC_FETCH_CA_FILE: the file contains private key material");
    // Exit code 2, like every other invalid setting
    assertThat(
            Ofc.commandLine(
                    new java.io.PrintWriter(java.io.Writer.nullWriter()),
                    new java.io.PrintWriter(java.io.Writer.nullWriter()))
                .execute(
                    "serve",
                    "--port",
                    "0",
                    "--database-url",
                    "jdbc:postgresql://127.0.0.1:1/ofc",
                    "--blob-store",
                    "file",
                    "--blob-dir",
                    tmp.resolve("blobs").toString(),
                    "--fetch-ca-file",
                    withKey.toString()))
        .isEqualTo(Ofc.EXIT_USAGE);
  }

  @Test
  void startsWithAValidCaFileAndServesTheReportEndpoint() throws Exception {
    TestTls tls = TestTls.generate(tmp, "localhost");
    try (ServeCommand.Running running =
        serve("--fetch-ca-file", tls.certificatePem().toString()).start()) {
      HttpResponse<String> response =
          CLIENT.send(
              HttpRequest.newBuilder(
                      URI.create("http://127.0.0.1:" + running.app().port() + "/v1/reports"))
                  .header("Content-Type", "application/vc+jwt")
                  .POST(HttpRequest.BodyPublishers.ofString("x.y.z"))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.body()).contains("GATEWAY_NOT_CONFIGURED");
    }
    assertThat(events()).contains("fetch.ca_file_loaded");
  }

  @Test
  void withoutGatewayWritesAreOffAndReadsWork() throws Exception {
    try (ServeCommand.Running running = serve().start()) {
      int port = running.app().port();
      HttpResponse<String> response = Http.get(port, "/v1/publisher");
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.body()).contains("GATEWAY_NOT_CONFIGURED");
      assertThat(Http.get(port, "/livez").statusCode()).isEqualTo(200);
      assertThat(Http.get(port, "/v1/artifacts?id=urn:x").statusCode()).isNotEqualTo(503);
      // The issuer directory is public and registered (PROJ-9)
      assertThat(Http.get(port, "/v1/issuers").statusCode()).isNotIn(404, 503);
    }
    assertThat(events()).contains("gateway.not_configured");
  }

  @Test
  void withGatewayFetchesItsJwksInTheBackground() throws Exception {
    try (TestGateway gateway = new TestGateway()) {
      int jwksPort = gateway.start("127.0.0.1", 0);
      String jwks = "http://localhost:" + jwksPort + "/jwks.json?tenant=secret-query";
      ServeCommand serve =
          serve(
              "--gateway-issuer", "https://gw.test/",
              "--gateway-audience", "ofc",
              "--gateway-jwks-url", jwks,
              "--gateway-publisher-label-claim", "org_name",
              "--fetch-allowed-hosts", "LOCALHOST",
              "--gateway-jwks-max-age", "30m");
      try (ServeCommand.Running running = serve.start()) {
        Map<String, Object> claims = TestGateway.claims("https://gw.test/", "ofc", "sub-1");
        claims.put("roles", List.of("ofc:publish"));
        claims.put("org_name", "Org");
        HttpResponse<String> response =
            CLIENT.send(
                HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + running.app().port() + "/v1/publisher"))
                    .header("Authorization", "Bearer " + gateway.rs256(claims))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
            .isEqualTo("{\"sub\":\"sub-1\",\"publisher\":true,\"label\":\"Org\"}");
        assertThat(gateway.jwksRequests()).isGreaterThanOrEqualTo(1);
        // AC-8: a fresh copy in the cache, so gateway-jwks is up (db is down: no database here)
        String health = health(running.app().port());
        assertThat(health)
            .contains("\"gateway-jwks\":{\"status\":\"up\",\"critical\":false,\"latencyMs\":");
      }
      assertThat(events())
          .containsExactly(
              "gateway.configured issuer=https://gw.test/ jwks=http://localhost/jwks.json");
    }
  }

  @Test
  void startsWhileTheGatewayIsUnreachable() throws Exception {
    ServeCommand serve =
        serve(
            "--gateway-issuer", "https://gw.test/",
            "--gateway-audience", "ofc",
            "--gateway-jwks-url", "http://127.0.0.1:1/jwks.json",
            "--fetch-allowed-hosts", "127.0.0.1",
            "--fetch-timeout", "500ms");
    try (ServeCommand.Running running = serve.start()) {
      int port = running.app().port();
      assertThat(Http.get(port, "/livez").statusCode()).isEqualTo(200);
      HttpResponse<String> response =
          CLIENT.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/publisher"))
                  .header("Authorization", "Bearer a.b.c")
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isIn(401, 503);
      // AC-8: no copy, never critical
      assertThat(health(port))
          .contains(
              "\"gateway-jwks\":{\"status\":\"down\",\"critical\":false,"
                  + "\"error\":\"no gateway JWKS copy younger than the max age\"}");
    }
  }

  /** Generated per test run, never a fixed value. */
  private final String healthToken = java.util.UUID.randomUUID().toString();

  private String health(int port) throws Exception {
    HttpResponse<String> response =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                .header("Authorization", "Bearer " + healthToken)
                .build(),
            HttpResponse.BodyHandlers.ofString());
    // db is down in these tests: no database
    assertThat(response.statusCode()).isEqualTo(503);
    return response.body();
  }

  @Test
  void parsesDurations() {
    assertThat(Durations.parse("30s")).isEqualTo(Duration.ofSeconds(30));
    assertThat(Durations.parse("90")).isEqualTo(Duration.ofSeconds(90));
    assertThat(Durations.parse("5m")).isEqualTo(Duration.ofMinutes(5));
    assertThat(Durations.parse("1H")).isEqualTo(Duration.ofHours(1));
    assertThat(Durations.parse("250ms")).isEqualTo(Duration.ofMillis(250));
    assertThat(Durations.parse("PT2H")).isEqualTo(Duration.ofHours(2));
    assertThatThrownBy(() -> Durations.parse("0s")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Durations.parse("PT-1S")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Durations.parse("x")).isInstanceOf(IllegalArgumentException.class);
  }
}
