package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-3 against the built image: the three health endpoints, the 401 without or with a wrong
 * token, and {@code /health} with the token generated when the environment started. Stopped
 * PostgreSQL and MinIO: {@link ContainersE2EIT}.
 */
class HealthE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  static String body(HttpResponse<byte[]> response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  /** {@code GET /health} with the token, checked against the OpenAPI document. */
  static HttpResponse<byte[]> health() throws IOException, InterruptedException {
    return Api.get("/health", "Authorization", "Bearer " + TestEnvironment.healthToken());
  }

  static JsonNode healthJson() throws IOException, InterruptedException {
    return JSON.readTree(health().body());
  }

  @Test
  void livezAndReadyzAnswer200WithoutDetails() throws IOException, InterruptedException {
    HttpResponse<byte[]> livez = Api.get("/livez");
    assertThat(livez.statusCode()).isEqualTo(200);
    assertThat(body(livez)).isEqualTo("{\"status\":\"up\"}");

    HttpResponse<byte[]> readyz = Api.get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(200);
    assertThat(body(readyz)).isEqualTo("{\"status\":\"up\"}");
    assertThat(readyz.headers().firstValue("Cache-Control")).hasValue("no-store");
  }

  @Test
  void healthRefusesRequestsWithoutTheToken() throws IOException, InterruptedException {
    String token = TestEnvironment.healthToken();
    for (String[] headers :
        new String[][] {
          {},
          {"Authorization", "Bearer wrong"},
          {"Authorization", "Bearer " + token + "x"},
          {"Authorization", "Basic " + token}
        }) {
      HttpResponse<byte[]> response = Api.get("/health", headers);
      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(response.body()).isEmpty();
      assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }
  }

  @Test
  void healthNamesEveryConfiguredComponentWithVersionAndCommit() throws Exception {
    // The gateway JWKS is served by the tests: start it and wait for the OFC's next fetch (AC-8)
    TestEnvironment.gateway();
    JsonNode body = healthJson();
    for (int i = 0; i < 90 && !"up".equals(body.path("status").asString()); i++) {
      Thread.sleep(1_000);
      body = healthJson();
    }

    assertThat(health().statusCode()).isEqualTo(200);
    assertThat(body.path("status").asString()).as(body.toString()).isEqualTo("up");
    assertThat(body.path("checks").propertyNames())
        .containsExactlyInAnyOrder("db", "storage", "gateway-jwks");
    for (String component : new String[] {"db", "storage"}) {
      JsonNode check = body.path("checks").path(component);
      assertThat(check.path("status").asString()).isEqualTo("up");
      assertThat(check.path("critical").asBoolean()).isTrue();
      assertThat(check.path("latencyMs").isIntegralNumber()).isTrue();
    }
    assertThat(body.path("checks").path("gateway-jwks").path("critical").asBoolean()).isFalse();
    assertThat(body.path("version").asString()).isNotBlank();
    assertThat(body.path("commit").asString()).isNotBlank();

    if (TestEnvironment.composeEnvironment()) {
      // AC-10: exactly the build arguments of the image
      String image = Docker.inspect(Docker.container("ofc"), "{{.Image}}");
      assertThat(body.path("commit").asString())
          .isEqualTo(
              Docker.inspect(
                  image, "{{index .Config.Labels \"org.opencontainers.image.revision\"}}"));
      assertThat(body.path("version").asString())
          .isEqualTo(
              Docker.inspect(
                  image, "{{index .Config.Labels \"org.opencontainers.image.version\"}}"));
    }
  }

  @Test
  void neitherTheTokenNorCredentialsAppearInResponsesOrLogs() throws Exception {
    String token = TestEnvironment.healthToken();
    Api.get("/health", "Authorization", "Bearer wrong-" + token);
    String response = body(health());
    assertThat(response)
        .doesNotContain(token)
        .doesNotContain("test-only-db-password")
        .doesNotContain("test-only-minio-password");
    if (TestEnvironment.composeEnvironment()) {
      String logs = Docker.run("logs", Docker.container("ofc"));
      assertThat(logs)
          .doesNotContain(token)
          .doesNotContain("test-only-db-password")
          .doesNotContain("test-only-minio-password");
    }
  }
}
