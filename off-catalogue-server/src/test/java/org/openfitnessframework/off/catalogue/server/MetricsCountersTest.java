package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.server.metrics.MetricsServer;

/**
 * PROJ-13 AC-12 to AC-14: a scrape, one upload, one publication, one ingest and one refused
 * request, a second scrape: the counters changed exactly by what happened; no label holds an id,
 * digest, {@code sub}, URL or issuer.
 */
class MetricsCountersTest {

  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  @TempDir static Path blobs;
  @TempDir static Path temp;

  private static ObservedCatalogue catalogue;
  private static MetricsServer metrics;

  @BeforeAll
  static void start() throws Exception {
    catalogue = new ObservedCatalogue(blobs, temp);
    metrics = MetricsServer.start("127.0.0.1", 0, CatalogueMetrics.REGISTRY);
  }

  @AfterAll
  static void stop() throws Exception {
    metrics.close();
    catalogue.close();
  }

  private static String scrapeText() throws Exception {
    HttpResponse<String> response =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + metrics.port() + MetricsServer.PATH))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("text/plain");
    return response.body();
  }

  /** Every sample line, {@code name{labels}} to value. */
  private static Map<String, Double> scrape() throws Exception {
    Map<String, Double> samples = new HashMap<>();
    for (String line : scrapeText().split("\n", -1)) {
      if (line.isBlank() || line.startsWith("#")) {
        continue;
      }
      int space = line.lastIndexOf(' ');
      samples.put(line.substring(0, space), Double.parseDouble(line.substring(space + 1)));
    }
    return samples;
  }

  private static Map<String, Double> changes(
      Map<String, Double> before, Map<String, Double> after) {
    Map<String, Double> changed = new HashMap<>();
    for (Map.Entry<String, Double> sample : after.entrySet()) {
      double delta = sample.getValue() - before.getOrDefault(sample.getKey(), 0.0);
      if (delta != 0) {
        changed.put(sample.getKey(), delta);
      }
    }
    return changed;
  }

  @Test
  void countersChangeExactlyByWhatHappened() throws Exception {
    byte[] evidence = "{\"evidence\":\"counted\"}".getBytes(StandardCharsets.UTF_8);
    String definition = ObservedCatalogue.measurement("https://example.org/definitions/m", "1.0");
    byte[] report = catalogue.report("https://issuer.test/reports/metrics-1");
    Map<String, Double> before = scrape();

    assertThat(catalogue.upload("publisher-1", "artifactType=evidence", evidence).statusCode())
        .isEqualTo(201);
    assertThat(catalogue.publishDefinition("publisher-1", definition).statusCode()).isEqualTo(201);
    assertThat(catalogue.ingest("publisher-1", report).statusCode()).isEqualTo(201);
    assertThat(
            catalogue
                .send("POST", "/v1/reports", report, "Content-Type", "application/vc+jwt")
                .statusCode())
        .isEqualTo(401);

    Map<String, Double> changed = changes(before, scrape());

    assertThat(changed)
        .containsEntry(
            "ofc_http_requests_total{code=\"\",method=\"POST\",route=\"/v1/artifacts\","
                + "status=\"201\"}",
            1.0)
        .containsEntry(
            "ofc_http_requests_total{code=\"\",method=\"POST\",route=\"/v1/definitions\","
                + "status=\"201\"}",
            1.0)
        .containsEntry(
            "ofc_http_requests_total{code=\"\",method=\"POST\",route=\"/v1/reports\","
                + "status=\"201\"}",
            1.0)
        .containsEntry(
            "ofc_http_requests_total{code=\"AUTHENTICATION_FAILED\",method=\"POST\","
                + "route=\"/v1/reports\",status=\"401\"}",
            1.0)
        .containsEntry(
            "ofc_uploads_total{artifact_type=\"evidence\",code=\"\",result=\"stored\"}", 1.0)
        .containsEntry(
            "ofc_upload_bytes_total{artifact_type=\"evidence\"}", (double) evidence.length)
        .containsEntry(
            "ofc_publications_total{artifact_type=\"definition\",code=\"\",result=\"stored\"}", 1.0)
        .containsEntry("ofc_reports_ingested_total{code=\"\",result=\"stored\"}", 1.0)
        .containsEntry(
            "ofc_reports_ingested_total{code=\"AUTHENTICATION_FAILED\",result=\"rejected\"}", 1.0)
        .containsEntry("ofc_artifacts_stored_total{artifact_type=\"evidence\"}", 1.0)
        .containsEntry("ofc_artifacts_stored_total{artifact_type=\"definition\"}", 1.0)
        .containsEntry("ofc_artifacts_stored_total{artifact_type=\"report\"}", 1.0)
        .containsEntry("ofc_blob_store_operations_total{operation=\"put\",result=\"created\"}", 1.0)
        .containsEntry("ofc_jwks_fetches_total{kind=\"issuer\",result=\"success\"}", 1.0)
        .containsEntry("ofc_issuer_jwks_cache_requests_total{result=\"miss\"}", 1.0)
        .containsEntry(
            "ofc_http_request_duration_seconds_count{method=\"POST\",route=\"/v1/artifacts\"}",
            1.0);
    // Exactly these requests, nothing else
    assertThat(changed.keySet())
        .filteredOn(k -> k.startsWith("ofc_http_requests_total"))
        .hasSize(4);
    assertThat(changed.keySet())
        .filteredOn(k ->
            k.startsWith("ofc_uploads_total")
                || k.startsWith("ofc_publications_total")
                || k.startsWith("ofc_reports_ingested_total"))
        .hasSize(4);
    assertThat(changed.keySet())
        .filteredOn(k -> k.startsWith("ofc_artifacts_stored_total"))
        .hasSize(3);
    assertThat(changed.keySet()).noneMatch(k -> k.startsWith("ofc_report_equivocations_total"));
    assertThat(changed.keySet())
        .anyMatch(
            k -> k.startsWith("ofc_db_query_duration_seconds_count{query=\"ArtifactQueries."));
  }

  @Test
  void labelsHoldNoIdDigestSubUrlOrIssuer() throws Exception {
    byte[] evidence = "{\"evidence\":\"labels\"}".getBytes(StandardCharsets.UTF_8);
    catalogue.upload("label-test-sub", "artifactType=evidence", evidence);
    catalogue.ingest("label-test-sub", catalogue.report("https://issuer.test/reports/label-1"));
    catalogue.get("/v1/artifacts/sha256/" + ObservedCatalogue.sha256(evidence) + "?q=label-query");

    String text = scrapeText();

    assertThat(text)
        .doesNotContain("label-test-sub")
        .doesNotContain(ObservedCatalogue.sha256(evidence))
        .doesNotContain("reports/label-1")
        .doesNotContain("issuer.test")
        .doesNotContain("label-query")
        .doesNotContain("127.0.0.1");
    assertThat(text).contains("route=\"/v1/artifacts/sha256/{hex}\"");
  }

  @Test
  void theManagementPortServesOnlyMetrics() throws Exception {
    HttpResponse<String> other =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + metrics.port() + "/health"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> post =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + metrics.port() + MetricsServer.PATH))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> head =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + metrics.port() + MetricsServer.PATH))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(other.statusCode()).isEqualTo(404);
    assertThat(post.statusCode()).isEqualTo(405);
    assertThat(head.statusCode()).isEqualTo(200);
    assertThat(head.body()).isEmpty();
  }
}
