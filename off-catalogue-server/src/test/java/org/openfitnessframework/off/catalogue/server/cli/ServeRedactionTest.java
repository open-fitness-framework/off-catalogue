package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.logging.CapturedLines;
import picocli.CommandLine;

/**
 * PROJ-13 AC-10 (configuration): {@code ofc serve} with a known database password, S3 secret,
 * health token and gateway token, running an upload, a publication, an ingest and {@code /health}:
 * no log line contains any of them, nor a body, payload or query string.
 */
class ServeRedactionTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @TempDir Path tmp;

  private static HttpResponse<String> send(
      int port, String method, String path, byte[] body, String... headers) throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .method(
                method,
                body.length == 0
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    if (headers.length > 0) {
      builder.headers(headers);
    }
    return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void noLineContainsAConfiguredSecret() throws Exception {
    String marker = UUID.randomUUID().toString().replace("-", "");
    String databasePassword = "db-password-" + marker;
    String s3Secret = "s3-secret-" + marker;
    String healthToken = "health-token-" + marker;
    String queryValue = "query-" + marker;
    Path passwordFile = Files.writeString(tmp.resolve("db-password"), databasePassword + "\n");
    Path s3SecretFile = Files.writeString(tmp.resolve("s3-secret"), s3Secret + "\n");
    Path healthTokenFile = Files.writeString(tmp.resolve("health-token"), healthToken);
    try (EmbeddedPostgres postgres = EmbeddedPostgres.builder().start();
        TestGateway gateway = new TestGateway();
        CapturedLines lines = CapturedLines.start(Level.DEBUG)) {
      String url = "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres";
      try (var pool = Database.pool(new DatabaseSettings(url, "postgres", null))) {
        Migrations.migrate(pool);
      }
      int jwksPort = gateway.start("127.0.0.1", 0);
      ServeCommand serve = new ServeCommand();
      new CommandLine(serve)
          .parseArgs(
              "--port", "0",
              "--host", "127.0.0.1",
              "--database-url", url,
              "--database-user", "postgres",
              "--database-password-file", passwordFile.toString(),
              "--blob-store", "s3",
              "--s3-endpoint", "http://127.0.0.1:1",
              "--s3-bucket", "ofc-test",
              "--s3-access-key-id", "test-access-key",
              "--s3-secret-access-key-file", s3SecretFile.toString(),
              "--s3-path-style", "true",
              "--health-token-file", healthTokenFile.toString(),
              "--gateway-issuer", "https://gw.test/",
              "--gateway-audience", "ofc",
              "--gateway-jwks-url", "http://localhost:" + jwksPort + "/jwks.json?k=" + queryValue,
              "--fetch-allowed-hosts", "localhost",
              "--fetch-timeout", "2s");
      serve.environment = Map.of("OFC_LOG_LEVEL", "DEBUG");
      Map<String, Object> claims = TestGateway.claims("https://gw.test/", "ofc", "sub-redaction");
      claims.put("roles", List.of("ofc:publish"));
      String token = gateway.es256(claims);
      TestReports.IssuerKey key = TestReports.generate("https://issuer.invalid/keys/1");
      byte[] report =
          TestReports.sign(
              key,
              TestReports.payload(
                  "https://issuer.invalid/jwks?token=" + queryValue,
                  "https://issuer.invalid/reports/" + marker,
                  1));
      try (ServeCommand.Running running = serve.start()) {
        int port = running.app().port();
        String auth = "Bearer " + token;
        HttpResponse<String> health =
            send(port, "GET", "/health", new byte[0], "Authorization", "Bearer " + healthToken);
        HttpResponse<String> upload =
            send(
                port,
                "POST",
                "/v1/artifacts?artifactType=evidence&x=" + queryValue,
                ("{\"body\":\"" + marker + "\"}").getBytes(StandardCharsets.UTF_8),
                "Authorization",
                auth,
                "Content-Type",
                "application/json");
        HttpResponse<String> publication =
            send(
                port,
                "POST",
                "/v1/definitions",
                definition("https://example.org/definitions/d-" + marker)
                    .getBytes(StandardCharsets.UTF_8),
                "Authorization",
                auth,
                "Content-Type",
                "application/json");
        HttpResponse<String> ingest =
            send(
                port,
                "POST",
                "/v1/reports",
                report,
                "Authorization",
                auth,
                "Content-Type",
                "application/vc+jwt");

        assertThat(health.statusCode()).isEqualTo(503);
        assertThat(upload.statusCode()).isEqualTo(503);
        assertThat(publication.statusCode()).isEqualTo(201);
        assertThat(ingest.statusCode()).isIn(422, 503);
      }
      String joined = String.join("", lines.lines());
      assertThat(joined)
          .contains("\"event\":\"server.started\"")
          .contains("\"event\":\"blob_store.unavailable\"")
          .contains("\"event\":\"definition.published\"")
          .contains("\"event\":\"jwks.fetch_failed\"")
          .contains("\"publisher\":\"sub-redaction\"")
          .doesNotContain(databasePassword)
          .doesNotContain(s3Secret)
          .doesNotContain(healthToken)
          .doesNotContain(token)
          .doesNotContain(token.substring(token.lastIndexOf('.') + 1))
          .doesNotContain(marker)
          .doesNotContain(new String(report, StandardCharsets.US_ASCII))
          .doesNotContain("?");
    }
  }

  private static String definition(String id) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\"1.0\",\"kind\":\"test\",\"name\":\"Smoke test\","
        + "\"assessedProperty\":\"starts\",\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Passes if the system starts.\",\"indeterminateCases\":[]}";
  }
}
