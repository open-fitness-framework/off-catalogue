package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-16 AC-20 (and AC-1 to AC-12, AC-18): POST /v1/artifacts against the built image with the
 * gateway keys of PROJ-5, generated at test time. Every response is checked against the OpenAPI
 * document; every stored upload is downloaded again and compared byte for byte.
 */
class UploadE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-uploader-" + RUN;
  private static final String OTHER = "e2e-other-" + RUN;

  /** The default limit of configurations: 1 MiB. */
  private static final int CONFIGURATION_LIMIT = 1 << 20;

  static String token(String sub, boolean publisher) {
    Map<String, Object> claims =
        TestGateway.claims(TestEnvironment.gatewayIssuer(), TestEnvironment.gatewayAudience(), sub);
    if (publisher) {
      claims.put("roles", List.of("ofc:publish"));
    }
    return TestEnvironment.gateway().es256(claims);
  }

  static String path(String type, @Nullable String id) {
    return "/v1/artifacts?artifactType="
        + type
        + (id == null ? "" : "&id=" + URLEncoder.encode(id, StandardCharsets.UTF_8));
  }

  private static String id(String name) {
    return "https://example.org/e2e/" + RUN + "/" + name;
  }

  static HttpResponse<byte[]> upload(
      String sub, String type, @Nullable String id, byte[] body, String mediaType, String... more)
      throws IOException, InterruptedException {
    List<String> headers =
        new ArrayList<>(
            List.of("Authorization", "Bearer " + token(sub, true), "Content-Type", mediaType));
    headers.addAll(List.of(more));
    return Api.post(
        path(type, id),
        HttpRequest.BodyPublishers.ofByteArray(body),
        headers.toArray(String[]::new));
  }

  private static byte[] bytes(String text) {
    return (text + " " + RUN).getBytes(StandardCharsets.UTF_8);
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
    assertThat(json(response).path("code").asString()).isEqualTo(code);
  }

  /** Downloads the bytes of an upload answer and compares them with what was sent. */
  static void assertStoredExactly(HttpResponse<byte[]> response, byte[] sent)
      throws IOException, InterruptedException {
    String hex = Sha256.of(sent).hex();
    assertThat(response.headers().firstValue("Location").orElseThrow())
        .endsWith("/v1/artifacts/sha256/" + hex);
    assertThat(json(response).path("digest").path("value").asString()).isEqualTo(hex);
    HttpResponse<byte[]> bytes = Api.get("/artifacts/sha256/" + hex);
    assertThat(bytes.statusCode()).isEqualTo(200);
    assertThat(bytes.body()).isEqualTo(sent);
  }

  @Test
  void uploadsEachOfTheSixTypes() throws Exception {
    Map<String, String> mediaTypes =
        Map.of(
            "method", "text/markdown; charset=utf-8",
            "schema", "application/schema+json",
            "schema-bundle", "application/zip",
            "codelist", "text/csv",
            "configuration", "application/yaml",
            "evidence", "application/json");
    for (Map.Entry<String, String> entry : mediaTypes.entrySet()) {
      String type = entry.getKey();
      byte[] body = bytes(type);
      String id = type.equals("evidence") ? null : id(type);
      HttpResponse<byte[]> response = upload(PUBLISHER, type, id, body, entry.getValue());
      assertThat(response.statusCode()).as(type).isEqualTo(201);
      JsonNode metadata = json(response);
      assertThat(metadata.path("artifactType").asString()).isEqualTo(type);
      assertThat(metadata.path("mediaType").asString()).isEqualTo(entry.getValue());
      assertThat(metadata.path("size").asLong()).isEqualTo(body.length);
      assertStoredExactly(response, body);
    }
  }

  @Test
  void anIdenticalReUploadIs200AndANewIdForAKnownDigestIs201() throws Exception {
    byte[] body = bytes("re-upload");
    HttpResponse<byte[]> first = upload(PUBLISHER, "schema", id("re"), body, "application/json");
    HttpResponse<byte[]> again = upload(PUBLISHER, "schema", id("re"), body, "application/json");
    HttpResponse<byte[]> newId = upload(PUBLISHER, "schema", id("re-2"), body, "application/json");

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(json(again)).isEqualTo(json(first));
    assertThat(newId.statusCode()).isEqualTo(201);
    assertThat(json(newId).path("ids").valueStream().map(JsonNode::asString).toList())
        .containsExactly(id("re"), id("re-2"));
    assertStoredExactly(newId, body);
  }

  @Test
  void refusesAnotherPublishersIdAndATokenWithoutRole() throws Exception {
    assertThat(upload(PUBLISHER, "codelist", id("owned"), bytes("owned"), "text/csv").statusCode())
        .isEqualTo(201);

    assertProblem(
        upload(OTHER, "codelist", id("owned"), bytes("taken"), "text/csv"),
        403,
        "ID_OWNED_BY_ANOTHER_PUBLISHER");
    assertProblem(
        Api.post(
            path("evidence", null),
            HttpRequest.BodyPublishers.ofByteArray(bytes("no role")),
            "Authorization",
            "Bearer " + token(PUBLISHER, false),
            "Content-Type",
            "text/plain"),
        403,
        "PUBLISHER_ROLE_REQUIRED");
    assertProblem(
        Api.post(
            path("evidence", null),
            HttpRequest.BodyPublishers.ofByteArray(bytes("no token")),
            "Content-Type",
            "text/plain"),
        401,
        "AUTHENTICATION_FAILED");
  }

  @Test
  void refusesATypeConflict() throws Exception {
    byte[] body = bytes("typed");
    assertThat(upload(PUBLISHER, "method", id("typed"), body, "text/plain").statusCode())
        .isEqualTo(201);

    assertProblem(
        upload(PUBLISHER, "schema", id("typed"), bytes("other"), "application/json"),
        409,
        "CONFLICTING_ID_TYPE");
    assertProblem(
        upload(PUBLISHER, "method", id("typed-2"), body, "text/markdown"),
        409,
        "CONFLICTING_DIGEST");
  }

  @Test
  void refusesABodyOverTheLimitWithAndWithoutContentLength() throws Exception {
    byte[] exact = new byte[CONFIGURATION_LIMIT];
    new Random(RUN.hashCode()).nextBytes(exact);
    HttpResponse<byte[]> accepted =
        upload(PUBLISHER, "configuration", id("exact"), exact, "text/plain");
    assertThat(accepted.statusCode()).isEqualTo(201);
    assertStoredExactly(accepted, exact);

    byte[] over = new byte[CONFIGURATION_LIMIT + 1];
    HttpRequest announced =
        HttpRequest.newBuilder(
                URI.create(TestEnvironment.baseUrl() + path("configuration", id("over-1"))))
            .timeout(Duration.ofMinutes(1))
            .expectContinue(true)
            .header("Authorization", "Bearer " + token(PUBLISHER, true))
            .header("Content-Type", "text/plain")
            .POST(HttpRequest.BodyPublishers.ofByteArray(over))
            .build();
    HttpResponse<byte[]> withLength =
        Api.CLIENT.send(announced, HttpResponse.BodyHandlers.ofByteArray());
    Api.validate("POST", path("configuration", id("over-1")), withLength);
    assertProblem(withLength, 413, "UPLOAD_TOO_LARGE");

    HttpResponse<byte[]> chunked =
        Api.post(
            path("configuration", id("over-2")),
            HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(over)),
            "Authorization",
            "Bearer " + token(PUBLISHER, true),
            "Content-Type",
            "text/plain");
    assertProblem(chunked, 413, "UPLOAD_TOO_LARGE");
    assertThat(
            Api.get(path("configuration", id("over-2")).replace("artifactType=configuration&", ""))
                .body())
        .asString(StandardCharsets.UTF_8)
        .contains("\"items\":[]");
  }

  @Test
  void refusesMediaTypesOffTheListAndActiveContent() throws Exception {
    assertProblem(
        upload(PUBLISHER, "schema-bundle", id("csv"), bytes("csv"), "text/csv"),
        415,
        "UNSUPPORTED_MEDIA_TYPE");
    assertProblem(
        upload(PUBLISHER, "evidence", null, bytes("html"), "text/html"),
        415,
        "ACTIVE_CONTENT_NOT_ACCEPTED");
    assertProblem(
        upload(PUBLISHER, "evidence", null, bytes("gz"), "text/plain", "Content-Encoding", "gzip"),
        415,
        "UNSUPPORTED_CONTENT_ENCODING");
  }

  @Test
  void checksTheContentDigest() throws Exception {
    byte[] body = bytes("digest");
    String wrong =
        "sha-256=:" + Base64.getEncoder().encodeToString(Sha256.of(bytes("x")).bytes()) + ":";
    assertProblem(
        upload(PUBLISHER, "evidence", null, body, "text/plain", "Content-Digest", wrong),
        422,
        "DIGEST_MISMATCH");
    assertThat(Api.get("/v1/artifacts/sha256/" + Sha256.of(body).hex()).statusCode())
        .isEqualTo(404);

    String right = "sha-256=:" + Base64.getEncoder().encodeToString(Sha256.of(body).bytes()) + ":";
    HttpResponse<byte[]> matching =
        upload(PUBLISHER, "evidence", null, body, "text/plain", "Content-Digest", right);
    assertThat(matching.statusCode()).isEqualTo(201);
    assertStoredExactly(matching, body);
  }

  @Test
  void refusesAReportWith422() throws Exception {
    assertProblem(
        upload(PUBLISHER, "report", id("report"), bytes("{}"), "application/json"),
        422,
        "ARTIFACT_TYPE_NOT_ACCEPTED");
  }

  /**
   * Uploads four 64 MiB schema bundles with different bytes at the same time; each answers {@code
   * 201} and downloads byte-identical (AC-19).
   */
  static void uploadFourParallelBundles(Path dir) throws Exception {
    long size = 64L << 20;
    List<Path> files = new ArrayList<>();
    Random random = new Random(UUID.randomUUID().getMostSignificantBits());
    byte[] chunk = new byte[1 << 20];
    for (int i = 0; i < 4; i++) {
      Path file = dir.resolve("bundle-" + i + ".zip");
      try (var out = Files.newOutputStream(file)) {
        for (long written = 0; written < size; written += chunk.length) {
          random.nextBytes(chunk);
          out.write(chunk);
        }
      }
      files.add(file);
    }
    String run = UUID.randomUUID().toString();
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Future<HttpResponse<byte[]>>> uploads = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        Path file = files.get(i);
        String id = "https://example.org/e2e/" + run + "/bundle-" + i;
        uploads.add(
            pool.submit(() ->
                Api.post(
                    path("schema-bundle", id),
                    HttpRequest.BodyPublishers.ofFile(file),
                    "Authorization",
                    "Bearer " + token(PUBLISHER, true),
                    "Content-Type",
                    "application/zip")));
      }
      for (int i = 0; i < 4; i++) {
        HttpResponse<byte[]> response = uploads.get(i).get();
        assertThat(response.statusCode())
            .as(new String(response.body(), StandardCharsets.UTF_8))
            .isEqualTo(201);
        Sha256 expected = digest(files.get(i));
        assertThat(json(response).path("digest").path("value").asString())
            .isEqualTo(expected.hex());
        assertThat(download("/artifacts/sha256/" + expected.hex()))
            .isEqualTo(size + " " + expected.hex());
      }
    } finally {
      pool.shutdown();
    }
  }

  private static Sha256 digest(Path file) throws IOException {
    var md = Sha256.newMessageDigest();
    try (InputStream in = Files.newInputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        md.update(buffer, 0, n);
      }
    }
    return Sha256.ofBytes(md.digest());
  }

  private static String download(String path) throws IOException, InterruptedException {
    HttpResponse<InputStream> response =
        Api.CLIENT.send(
            HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + path))
                .timeout(Duration.ofMinutes(5))
                .build(),
            HttpResponse.BodyHandlers.ofInputStream());
    assertThat(response.statusCode()).isEqualTo(200);
    var md = Sha256.newMessageDigest();
    long size = 0;
    try (InputStream in = response.body()) {
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        md.update(buffer, 0, n);
        size += n;
      }
    }
    return size + " " + Sha256.ofBytes(md.digest()).hex();
  }
}
