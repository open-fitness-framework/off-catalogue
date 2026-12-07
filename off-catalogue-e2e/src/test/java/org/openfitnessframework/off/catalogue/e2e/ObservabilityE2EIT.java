package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-13 AC-16 against the built image: {@code /metrics} on the published management port with
 * {@code ofc_build_info}, {@code 404} for {@code /metrics} on the API port, the request id, and
 * every log line of the OFC container a JSON object with {@code ts}, {@code level} and {@code
 * event}.
 */
class ObservabilityE2EIT {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The management port as published by the test environment (default: host of BASE_URL:9464). */
  static String metricsUrl() {
    URI base = URI.create(TestEnvironment.baseUrl());
    return TestEnvironment.env(
        "OFC_E2E_METRICS_URL", base.getScheme() + "://" + base.getHost() + ":9464/metrics");
  }

  private static HttpResponse<String> get(String url, String... headers) throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET();
    if (headers.length > 0) {
      builder.headers(headers);
    }
    return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void metricsAnswerWithTheBuildOnTheManagementPortOnly() throws Exception {
    HttpResponse<String> metrics = get(metricsUrl());

    assertThat(metrics.statusCode()).isEqualTo(200);
    assertThat(metrics.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/plain");
    assertThat(metrics.body())
        .contains("ofc_build_info{")
        .contains("ofc_db_pool_connections{state=\"active\"}")
        .contains("process_resident_memory_bytes");
    assertThat(get(TestEnvironment.baseUrl() + "/metrics").statusCode()).isEqualTo(404);
  }

  @Test
  void theRequestIdIsTakenOverAndReturned() throws Exception {
    String id = "e2e-" + UUID.randomUUID();

    HttpResponse<String> taken = get(TestEnvironment.baseUrl() + "/livez", "X-Request-Id", id);
    HttpResponse<String> invalid =
        get(TestEnvironment.baseUrl() + "/livez", "X-Request-Id", "not valid!");

    assertThat(taken.headers().firstValue("X-Request-Id")).hasValue(id);
    assertThat(invalid.headers().firstValue("X-Request-Id").orElseThrow())
        .isNotEqualTo("not valid!")
        .matches("[A-Za-z0-9._-]{1,128}");
  }

  @Test
  void everyLogLineOfTheContainerIsAJsonObjectWithTsLevelAndEvent() throws Exception {
    assumeTrue(
        TestEnvironment.composeEnvironment(),
        "SERVICES is not set: no compose test environment to read logs from");
    String id = "e2e-log-" + UUID.randomUUID();
    // A refused write: logged at INFO with its request id
    HttpResponse<byte[]> refused =
        Api.post(
            "/v1/artifacts?artifactType=evidence",
            HttpRequest.BodyPublishers.ofString("{}"),
            "Content-Type",
            "application/json",
            "X-Request-Id",
            id);
    assertThat(refused.statusCode()).isEqualTo(401);
    String ofc = Docker.container("ofc");

    // The server writes through a queue: wait until the line of the request is out
    List<String> lines = List.of();
    for (int attempt = 0; attempt < 20; attempt++) {
      lines = List.of(Docker.run("logs", ofc).split("\n", -1));
      if (lines.stream().anyMatch(l -> l.contains(id))) {
        break;
      }
      Thread.sleep(500);
    }

    List<String> nonEmpty = lines.stream().filter(l -> !l.isBlank()).toList();
    assertThat(nonEmpty).isNotEmpty();
    for (String line : nonEmpty) {
      JsonNode node = JSON.readTree(line);
      assertThat(node.isObject()).as(line).isTrue();
      assertThat(node.path("ts").asString())
          .as(line)
          .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
      assertThat(node.path("level").asString()).as(line).isIn("ERROR", "WARN", "INFO", "DEBUG");
      assertThat(node.path("event").asString()).as(line).isNotBlank();
    }
    assertThat(nonEmpty)
        .anyMatch(l -> l.contains("\"event\":\"server.started\""))
        .anyMatch(l -> l.contains("\"event\":\"http.request\"") && l.contains(id));
    assertThat(String.join("\n", nonEmpty)).doesNotContain("test-only-minio-password");
  }
}
