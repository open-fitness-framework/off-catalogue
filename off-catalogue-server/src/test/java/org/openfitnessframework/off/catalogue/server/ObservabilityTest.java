package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.server.logging.CapturedLines;
import org.openfitnessframework.off.catalogue.server.metrics.ServerMetrics;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-13 AC-1, AC-3, AC-4, AC-7, AC-8, EC-1, EC-3: request ids, the access log, the request
 * context on every line of a request, and errors with and without trace.
 */
class ObservabilityTest {

  @TempDir static Path blobs;
  @TempDir static Path temp;

  private static ObservedCatalogue catalogue;

  private CapturedLines lines;

  @BeforeAll
  static void start() throws Exception {
    catalogue = new ObservedCatalogue(blobs, temp);
  }

  @AfterAll
  static void stop() throws Exception {
    catalogue.close();
  }

  @BeforeEach
  void capture() {
    lines = CapturedLines.start(Level.DEBUG);
  }

  @AfterEach
  void release() {
    catalogue.explode = false;
    lines.close();
  }

  private static String requestId(HttpResponse<?> response) {
    return response.headers().firstValue("X-Request-Id").orElseThrow();
  }

  private JsonNode accessLine(String requestId) {
    return lines.events("http.request").stream()
        .filter(n -> n.path("requestId").asString().equals(requestId))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no http.request for " + requestId));
  }

  // --- AC-7, EC-1 ---

  @Test
  void takesOverAValidRequestIdAndReturnsIt() throws Exception {
    String id = "gw-1._A-z9" + "x".repeat(118);
    assertThat(id).hasSize(128);

    HttpResponse<byte[]> response = catalogue.get("/v1/artifacts?id=urn:x:a", "X-Request-Id", id);

    assertThat(requestId(response)).isEqualTo(id);
    assertThat(accessLine(id).path("requestId").asString()).isEqualTo(id);
  }

  @Test
  void generatesAnIdForAMissingOrInvalidOne() throws Exception {
    HttpResponse<byte[]> none = catalogue.get("/livez");
    HttpResponse<byte[]> tooLong = catalogue.get("/livez", "X-Request-Id", "a".repeat(129));
    HttpResponse<byte[]> badCharacters =
        catalogue.get("/livez", "X-Request-Id", "has space/and\"quote");
    HttpResponse<byte[]> empty = catalogue.get("/livez", "X-Request-Id", "");

    List<String> ids =
        List.of(requestId(none), requestId(tooLong), requestId(badCharacters), requestId(empty));
    assertThat(ids).doesNotHaveDuplicates().allMatch(i -> i.matches("[A-Za-z0-9._-]{1,128}"));
    assertThat(ids).doesNotContain("a".repeat(129), "");
    for (String id : ids) {
      assertThat(accessLine(id).path("status").asInt()).isEqualTo(200);
    }
  }

  // --- AC-8, EC-3 ---

  @Test
  void readsAreLoggedAtDebugWithTheRouteTemplateAndNoPathOrQuery() throws Exception {
    String hex = "ab".repeat(32);
    HttpResponse<byte[]> missing =
        catalogue.get("/v1/artifacts/sha256/" + hex + "?secret=query-value");
    HttpResponse<byte[]> search =
        catalogue.send(
            "POST",
            "/v1/reports/search",
            "{}".getBytes(StandardCharsets.UTF_8),
            "Content-Type",
            "application/json");

    JsonNode read = accessLine(requestId(missing));
    assertThat(read.path("level").asString()).isEqualTo("DEBUG");
    assertThat(read.path("method").asString()).isEqualTo("GET");
    assertThat(read.path("route").asString()).isEqualTo("/v1/artifacts/sha256/{hex}");
    assertThat(read.path("status").isInt()).isTrue();
    assertThat(read.path("status").asInt()).isEqualTo(404);
    assertThat(read.path("code").asString()).isEqualTo("ARTIFACT_NOT_FOUND");
    assertThat(read.path("durationMs").isNumber()).isTrue();
    JsonNode searched = accessLine(requestId(search));
    assertThat(searched.path("level").asString()).isEqualTo("DEBUG");
    assertThat(searched.path("method").asString()).isEqualTo("POST");
    assertThat(searched.path("route").asString()).isEqualTo("/v1/reports/search");
    assertThat(String.join("", lines.lines())).doesNotContain(hex).doesNotContain("query-value");
  }

  @Test
  void anUnknownPathIsUnmatchedAndMetricsAreNotOnTheApiPort() throws Exception {
    HttpResponse<byte[]> metrics = catalogue.get("/metrics");

    assertThat(metrics.statusCode()).isEqualTo(404);
    JsonNode line = accessLine(requestId(metrics));
    assertThat(line.path("route").asString()).isEqualTo("unmatched");
    assertThat(line.path("status").asInt()).isEqualTo(404);
  }

  @Test
  void writesAreLoggedAtInfoAndEveryLineCarriesRequestIdAndPublisher() throws Exception {
    byte[] body = "{\"evidence\":\"observability\"}".getBytes(StandardCharsets.UTF_8);

    HttpResponse<byte[]> response =
        catalogue.upload("sub \"quoted\" \\ é中", "artifactType=evidence", body);

    assertThat(response.statusCode()).isEqualTo(201);
    String id = requestId(response);
    JsonNode access = accessLine(id);
    assertThat(access.path("level").asString()).isEqualTo("INFO");
    assertThat(access.path("route").asString()).isEqualTo("/v1/artifacts");
    assertThat(access.has("code")).isFalse();
    List<JsonNode> ofRequest =
        lines.json().stream().filter(n -> n.path("requestId").asString().equals(id)).toList();
    assertThat(ofRequest)
        .extracting(n -> n.path("event").asString())
        .contains("artifact.stored", "artifact.uploaded", "http.request");
    // EC-5: escaped by the encoder, read back exactly
    assertThat(ofRequest)
        .allSatisfy(
            n -> assertThat(n.path("publisher").asString()).isEqualTo("sub \"quoted\" \\ é中"));
    JsonNode stored =
        ofRequest.stream()
            .filter(n -> n.path("event").asString().equals("artifact.stored"))
            .findFirst()
            .orElseThrow();
    assertThat(stored.path("size").isNumber()).isTrue();
    assertThat(stored.path("size").asLong()).isEqualTo(body.length);
    assertThat(stored.path("ts").asString())
        .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
  }

  @Test
  void aRefusedWriteLogsItsCodeAndNoTrace() throws Exception {
    HttpResponse<byte[]> refused =
        catalogue.send(
            "POST",
            "/v1/artifacts?artifactType=evidence",
            new byte[] {1},
            "Content-Type",
            "application/json");

    assertThat(refused.statusCode()).isEqualTo(401);
    String id = requestId(refused);
    JsonNode access = accessLine(id);
    assertThat(access.path("level").asString()).isEqualTo("INFO");
    assertThat(access.path("code").asString()).isEqualTo("AUTHENTICATION_FAILED");
    assertThat(lines.json())
        .filteredOn(n -> n.path("requestId").asString().equals(id))
        .noneMatch(n -> n.has("stackTrace"))
        .noneMatch(n -> n.has("publisher"))
        .anyMatch(n -> n.path("event").asString().equals("artifact.upload_rejected"));
  }

  // --- EC-4 ---

  @Test
  void aClientThatDisconnectsDuringADownloadGetsAnAccessLineAndNoErrorEvent() throws Exception {
    byte[] body = new byte[4 * 1024 * 1024];
    java.util.Arrays.fill(body, (byte) 'a');
    body[0] = '"';
    body[body.length - 1] = '"';
    HttpResponse<byte[]> stored = catalogue.upload("publisher-1", "artifactType=evidence", body);
    assertThat(stored.statusCode()).isEqualTo(201);
    String hex = ObservedCatalogue.sha256(body);
    String id = "disconnect-" + hex.substring(0, 8);
    lines.clear();

    try (java.net.Socket socket =
        new java.net.Socket(
            java.net.InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), catalogue.port())) {
      socket
          .getOutputStream()
          .write(
              ("GET /artifacts/sha256/"
                      + hex
                      + " HTTP/1.1\r\nHost: x\r\nX-Request-Id: "
                      + id
                      + "\r\n\r\n")
                  .getBytes(StandardCharsets.US_ASCII));
      byte[] start = new byte[1024];
      assertThat(socket.getInputStream().read(start)).isPositive();
      assertThat(new String(start, StandardCharsets.US_ASCII)).startsWith("HTTP/1.1 200");
      socket.setSoLinger(true, 0);
    }

    @org.jspecify.annotations.Nullable JsonNode access = null;
    for (int attempt = 0; attempt < 100 && access == null; attempt++) {
      access =
          lines.events("http.request").stream()
              .filter(n -> n.path("requestId").asString().equals(id))
              .findFirst()
              .orElse(null);
      if (access == null) {
        Thread.sleep(100);
      }
    }
    if (access == null) {
      throw new AssertionError("no http.request of the aborted download");
    }
    assertThat(access.path("status").asInt()).isEqualTo(200);
    assertThat(access.path("durationMs").isNumber()).isTrue();
    assertThat(lines.json())
        .filteredOn(n -> n.path("requestId").asString().equals(id))
        .noneMatch(n -> n.path("level").asString().equals("ERROR"))
        .noneMatch(n -> n.path("event").asString().equals("request.failed"));
  }

  // --- AC-4 ---

  @Test
  void anUnexpectedErrorLogsItsClassAndTheFullTrace() throws Exception {
    catalogue.explode = true;

    HttpResponse<byte[]> failed =
        catalogue.upload(
            "publisher-1",
            "artifactType=evidence",
            "{\"x\":\"boom\"}".getBytes(StandardCharsets.UTF_8));

    assertThat(failed.statusCode()).isEqualTo(500);
    assertThat(new String(failed.body(), StandardCharsets.UTF_8)).contains("INTERNAL_ERROR");
    String id = requestId(failed);
    JsonNode error = lines.events("request.failed").getLast();
    assertThat(error.path("level").asString()).isEqualTo("ERROR");
    assertThat(error.path("requestId").asString()).isEqualTo(id);
    assertThat(error.path("error").asString()).isEqualTo(IllegalStateException.class.getName());
    assertThat(error.path("stackTrace").asString())
        .startsWith("java.lang.IllegalStateException: simulated failure\n")
        .contains("\tat ");
    assertThat(accessLine(id).path("code").asString()).isEqualTo("INTERNAL_ERROR");
  }

  @Test
  void writeRouteLevelsFollowReadVersusWrite() {
    assertThat(RequestLog.isWrite("POST", "/v1/reports")).isTrue();
    assertThat(RequestLog.isWrite("POST", "/v1/artifacts")).isTrue();
    assertThat(RequestLog.isWrite("POST", "/v1/definitions")).isTrue();
    assertThat(RequestLog.isWrite("POST", "/v1/profiles")).isTrue();
    assertThat(RequestLog.isWrite("POST", "/v1/reports/search")).isFalse();
    assertThat(RequestLog.isWrite("GET", "/v1/artifacts")).isFalse();
    assertThat(RequestLog.isWrite("HEAD", "/v1/artifacts/sha256/{hex}")).isFalse();
    assertThat(RequestLog.method(io.javalin.http.HandlerType.QUERY)).isEqualTo("OTHER");
    assertThat(ServerMetrics.code(null)).isEmpty();
  }
}
