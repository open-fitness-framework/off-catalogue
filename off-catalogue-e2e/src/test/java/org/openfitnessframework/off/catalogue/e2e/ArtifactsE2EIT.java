package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The artifact endpoints against the built image, with artifacts seeded directly into the test
 * environment's PostgreSQL and MinIO. Every response is checked against the OpenAPI document.
 */
class ArtifactsE2EIT {

  private static final Publisher PUBLISHER = new Publisher("test-publisher", null);

  private static final String IMMUTABLE = "public, max-age=31536000, immutable";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Unique per run, so that the tests can run again against the same environment. */
  private static final String RUN = UUID.randomUUID().toString();

  private static Sha256 seed(String type, @Nullable String id, String content, String mediaType)
      throws IOException {
    return TestEnvironment.store()
        .store(
            PUBLISHER,
            new StoreRequest(type, mediaType, id, null),
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))
        .digest();
  }

  private static String id(String name) {
    return "https://example.org/e2e/" + RUN + "/" + name;
  }

  private static String q(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    if (response.body().length > 0) {
      assertThat(json(response).path("code").asString()).isEqualTo(code);
    }
  }

  private static void assertArtifactHeaders(HttpResponse<byte[]> response, Sha256 digest) {
    var h = response.headers();
    assertThat(h.firstValue("ETag")).hasValue("\"" + digest.hex() + "\"");
    assertThat(h.firstValue("Repr-Digest")).hasValue("sha-256=:" + digest.base64() + ":");
    assertThat(h.firstValue("Cache-Control")).hasValue(IMMUTABLE);
    assertThat(h.firstValue("X-Content-Type-Options")).hasValue("nosniff");
    assertThat(h.firstValue("Content-Security-Policy")).hasValue("sandbox; default-src 'none'");
    assertThat(h.firstValue("Accept-Ranges")).hasValue("none");
    assertThat(h.firstValue("Content-Encoding").orElse("identity")).isEqualTo("identity");
  }

  @Test
  void servesReportBytesFromPostgres() throws Exception {
    String content = "{\"report\":\"" + RUN + "\"}";
    Sha256 digest = seed("report", id("report"), content, "application/json");

    HttpResponse<byte[]> response =
        Api.get("/artifacts/sha256/" + digest.hex(), "Accept-Encoding", "gzip");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo(content);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
    assertThat(response.headers().firstValue("Content-Length"))
        .hasValue(String.valueOf(content.length()));
    assertArtifactHeaders(response, digest);
  }

  @Test
  void servesEvidenceBytesFromMinio() throws Exception {
    String content = "evidence " + RUN;
    Sha256 digest = seed("evidence", null, content, "text/plain");

    HttpResponse<byte[]> get = Api.get("/artifacts/sha256/" + digest.hex(), "Range", "bytes=0-3");
    assertThat(get.statusCode()).isEqualTo(200);
    assertThat(new String(get.body(), StandardCharsets.UTF_8)).isEqualTo(content);
    assertThat(get.headers().firstValue("Content-Type")).hasValue("text/plain");
    assertArtifactHeaders(get, digest);

    HttpResponse<byte[]> head = Api.send("HEAD", "/artifacts/sha256/" + digest.hex());
    assertThat(head.statusCode()).isEqualTo(200);
    assertThat(head.body()).isEmpty();
    assertThat(head.headers().firstValue("Content-Length"))
        .isEqualTo(get.headers().firstValue("Content-Length"));
    assertArtifactHeaders(head, digest);

    String etag = "\"" + digest.hex() + "\"";
    HttpResponse<byte[]> notModified =
        Api.get("/artifacts/sha256/" + digest.hex(), "If-None-Match", etag);
    assertThat(notModified.statusCode()).isEqualTo(304);
    assertThat(notModified.body()).isEmpty();
    assertThat(
            Api.get("/artifacts/sha256/" + digest.hex(), "If-None-Match", "\"other\"").statusCode())
        .isEqualTo(200);
  }

  @Test
  void servesAnEmptyArtifact() throws Exception {
    Sha256 digest = seed("evidence", null, "", "application/octet-stream");
    HttpResponse<byte[]> response = Api.get("/artifacts/sha256/" + digest.hex());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Length")).hasValue("0");
    assertThat(digest.hex()).startsWith("e3b0c442");
  }

  @Test
  void answers404And400ForBytes() throws Exception {
    String unknown = Sha256.of(("unknown " + RUN).getBytes(StandardCharsets.UTF_8)).hex();
    assertProblem(Api.get("/artifacts/sha256/" + unknown), 404, "ARTIFACT_NOT_FOUND");
    HttpResponse<byte[]> head = Api.send("HEAD", "/artifacts/sha256/" + unknown);
    assertProblem(head, 404, "ARTIFACT_NOT_FOUND");
    assertThat(head.body()).isEmpty();
    assertProblem(
        Api.get("/artifacts/sha256/" + unknown.toUpperCase(Locale.ROOT)), 400, "INVALID_DIGEST");
  }

  @Test
  void answers500WhenAnObjectIsMissing() throws Exception {
    Sha256 digest = seed("method", id("method-missing"), "method " + RUN, "text/plain");
    var settings = TestEnvironment.s3Settings();
    try (S3Client s3 =
        S3Client.builder()
            .region(Region.of(settings.region()))
            .endpointOverride(
                java.net.URI.create(java.util.Objects.requireNonNull(settings.endpoint())))
            .forcePathStyle(true)
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey())))
            .httpClient(UrlConnectionHttpClient.create())
            .build()) {
      s3.deleteObject(b -> b.bucket(settings.bucket()).key(digest.blobKey()));
    }

    assertProblem(Api.get("/artifacts/sha256/" + digest.hex()), 500, "ARTIFACT_BYTES_MISSING");
  }

  @Test
  void resolvesAnArtifactRef() throws Exception {
    String id = id("profile") + "?v=1&x=a+b";
    Sha256 digest = seed("profile", id, "profile " + RUN, "application/json");

    HttpResponse<byte[]> response =
        Api.get("/v1/artifacts/resolve?id=" + q(id) + "&digest=" + digest.hex());

    assertThat(response.statusCode()).isEqualTo(308);
    assertThat(response.headers().firstValue("Location").orElseThrow())
        .endsWith("/artifacts/sha256/" + digest.hex());
    assertThat(response.headers().firstValue("Cache-Control")).hasValue(IMMUTABLE);
  }

  @Test
  void answers404ForPairsThatAreNotHeld() throws Exception {
    Sha256 a = seed("definition", id("def-a"), "a " + RUN, "application/json");
    Sha256 b = seed("definition", id("def-b"), "b " + RUN, "application/json");
    Sha256 evidence = seed("evidence", null, "ev " + RUN, "text/plain");
    String unknown = Sha256.of(("none " + RUN).getBytes(StandardCharsets.UTF_8)).hex();

    for (String query :
        List.of(
            "id=" + q(id("def-b")) + "&digest=" + a.hex(),
            "id=" + q(id("def-a")) + "&digest=" + b.hex(),
            "id=" + q(id("def-a")) + "&digest=" + evidence.hex(),
            "id=" + q(id("nothing")) + "&digest=" + unknown)) {
      assertProblem(Api.get("/v1/artifacts/resolve?" + query), 404, "ARTIFACT_NOT_FOUND");
    }
  }

  @Test
  void answers400ForInvalidResolveParameters() throws Exception {
    String digest = "a".repeat(64);
    assertProblem(Api.get("/v1/artifacts/resolve?digest=" + digest), 400, "MISSING_PARAMETER");
    assertProblem(Api.get("/v1/artifacts/resolve?id=urn:a"), 400, "MISSING_PARAMETER");
    assertProblem(
        Api.get("/v1/artifacts/resolve?id=relative&digest=" + digest), 400, "INVALID_ARTIFACT_ID");
    assertProblem(
        Api.get("/v1/artifacts/resolve?id=urn:" + "a".repeat(2045) + "&digest=" + digest),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        Api.get("/v1/artifacts/resolve?id=urn:a&digest=" + digest.toUpperCase(Locale.ROOT)),
        400,
        "INVALID_DIGEST");
  }

  @Test
  void servesMetadata() throws Exception {
    String content = "schema " + RUN;
    Sha256 digest = seed("schema", id("schema-z"), content, "application/schema+json");
    seed("schema", id("schema-a"), content, "application/schema+json");

    HttpResponse<byte[]> response = Api.get("/v1/artifacts/sha256/" + digest.hex());

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json(response);
    assertThat(body.path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    assertThat(body.path("digest").path("value").asString()).isEqualTo(digest.hex());
    assertThat(body.path("size").asLong()).isEqualTo(content.length());
    assertThat(body.path("mediaType").asString()).isEqualTo("application/schema+json");
    assertThat(body.path("artifactType").asString()).isEqualTo("schema");
    assertThat(body.path("storedAt").asString()).endsWith("Z");
    assertThat(body.path("ids").valueStream().map(JsonNode::asString).toList())
        .containsExactly(id("schema-a"), id("schema-z"));
    assertThat(body.path("idsTruncated").asBoolean()).isFalse();
    assertThat(body.path("href").asString()).endsWith("/artifacts/sha256/" + digest.hex());

    assertProblem(
        Api.get("/v1/artifacts/sha256/" + Sha256.of(new byte[] {1, 2}).hex()),
        404,
        "ARTIFACT_NOT_FOUND");
    assertProblem(Api.get("/v1/artifacts/sha256/xyz"), 400, "INVALID_DIGEST");
  }

  @Test
  void pagesTheVersionsOfAnId() throws Exception {
    String id = id("versions");
    List<String> stored = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      stored.add(seed("codelist", id, "version " + i + " " + RUN, "text/csv").hex());
    }

    List<String> seen = new ArrayList<>();
    String next = "/v1/artifacts?id=" + q(id) + "&limit=2";
    int pages = 0;
    while (next != null) {
      HttpResponse<byte[]> response = Api.get(next);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      body.path("items").forEach(item -> seen.add(item.path("digest").path("value").asString()));
      if (body.has("next")) {
        String url = body.path("next").asString();
        assertThat(response.headers().firstValue("Link")).hasValue("<" + url + ">; rel=\"next\"");
        next = url.substring(url.indexOf("/v1/"));
      } else {
        assertThat(response.headers().firstValue("Link")).isEmpty();
        next = null;
      }
      pages++;
    }
    assertThat(pages).isEqualTo(3);
    assertThat(seen).containsExactlyInAnyOrderElementsOf(stored).doesNotHaveDuplicates();

    HttpResponse<byte[]> unknown = Api.get("/v1/artifacts?id=" + q(id("unknown")));
    assertThat(unknown.statusCode()).isEqualTo(200);
    assertThat(json(unknown).path("items").isEmpty()).isTrue();

    assertProblem(Api.get("/v1/artifacts"), 400, "MISSING_PARAMETER");
    assertProblem(Api.get("/v1/artifacts?id=" + q(id) + "&limit=0"), 400, "INVALID_LIMIT");
    assertProblem(Api.get("/v1/artifacts?id=" + q(id) + "&limit=1001"), 400, "INVALID_LIMIT");
    assertProblem(Api.get("/v1/artifacts?id=" + q(id) + "&cursor=nope"), 400, "INVALID_CURSOR");
  }
}
