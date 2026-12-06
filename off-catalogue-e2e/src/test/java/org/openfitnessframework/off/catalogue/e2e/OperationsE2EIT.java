package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs against the built image in the test environment ({@code deploy/compose.test.yml}): the
 * OpenAPI document and the probes.
 */
class OperationsE2EIT {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private static String baseUrl() {
    String url = Objects.requireNonNull(System.getenv("BASE_URL"), "BASE_URL is not set");
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(baseUrl() + path))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
    return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static Schema openApi31Schema() throws IOException {
    try (InputStream in =
        Objects.requireNonNull(
            OperationsE2EIT.class.getResourceAsStream("/oas/openapi-3.1-schema-2022-10-07.json"))) {
      return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
          .getSchema(new String(in.readAllBytes(), StandardCharsets.UTF_8), InputFormat.JSON);
    }
  }

  @Test
  void servesAValidOpenApi31Document() throws IOException, InterruptedException {
    HttpResponse<String> response = get("/openapi.json");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .get()
        .asString()
        .startsWith("application/json");
    JsonNode document = JsonMapper.builder().build().readTree(response.body());
    assertThat(document.path("openapi").asString()).startsWith("3.1.");
    assertThat(openApi31Schema().validate(response.body(), InputFormat.JSON)).isEmpty();
    assertThat(document.path("paths").has("/livez")).isTrue();
    assertThat(document.path("paths").has("/readyz")).isTrue();
    assertThat(document.path("paths").has("/health")).isTrue();
  }

  @Test
  void isLiveAndReady() throws IOException, InterruptedException {
    assertThat(get("/livez").statusCode()).isEqualTo(200);
    HttpResponse<String> readyz = get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(200);
    assertThat(readyz.body()).isEqualTo("{\"status\":\"up\"}");
  }
}
