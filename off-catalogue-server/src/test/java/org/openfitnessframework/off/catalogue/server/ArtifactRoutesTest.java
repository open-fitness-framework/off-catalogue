package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobNotFoundException;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ArtifactRoutesTest {

  private static final Publisher PUBLISHER = new Publisher("test-publisher", null);

  private static final String IMMUTABLE = "public, max-age=31536000, immutable";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());

  private static EmbeddedPostgres postgres;
  private static int databases;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private SwitchableBlobStore blobStore;
  private ArtifactStore store;
  private Javalin app;
  private ListAppender<ILoggingEvent> logs;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    String name = "routes_" + ++databases;
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name,
                "postgres",
                null));
    Migrations.migrate(pool);
    blobStore = new SwitchableBlobStore(new FileBlobStore(blobs));
    store =
        new ArtifactStore(
            pool,
            blobStore,
            Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC),
            temp);
    app = start(PublicUrls.relative());
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ArtifactRoutes.class)).addAppender(logs);
  }

  private Javalin start(PublicUrls urls) {
    ArtifactRoutes routes = new ArtifactRoutes(store, urls);
    return CatalogueServer.create(
            "127.0.0.1", 0, TestHealth.alwaysReady(), OpenApiDocument.load(), routes::register)
        .start();
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(ArtifactRoutes.class)).detachAppender(logs);
    app.stop();
    pool.close();
  }

  // --- helpers ---

  private Sha256 seed(String type, @Nullable String id, byte[] bytes, String mediaType)
      throws IOException {
    return store
        .store(
            PUBLISHER, new StoreRequest(type, mediaType, id, null), new ByteArrayInputStream(bytes))
        .digest();
  }

  private Sha256 seed(String type, @Nullable String id, String content) throws IOException {
    return seed(type, id, content.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  private HttpResponse<byte[]> send(String method, String pathAndQuery, String... headers)
      throws IOException, InterruptedException {
    return send(app, method, pathAndQuery, headers);
  }

  private static HttpResponse<byte[]> send(
      Javalin server, String method, String pathAndQuery, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + pathAndQuery))
            .timeout(Duration.ofSeconds(20))
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (headers.length > 0) {
      builder.headers(headers);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    String path = URI.create(pathAndQuery).getRawPath();
    List<String> errors =
        CONTRACT.validate(method, path, response.statusCode(), response.headers(), response.body());
    assertThat(errors).as("OpenAPI contract of %s %s", method, pathAndQuery).isEmpty();
    return response;
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    if (response.body().length > 0) {
      JsonNode body = json(response);
      assertThat(body.path("code").asString()).isEqualTo(code);
      assertThat(body.path("status").asInt()).isEqualTo(status);
    }
  }

  private static String hex(Sha256 digest) {
    return digest.hex();
  }

  private List<String> logLines(Level level) {
    return logs.list.stream()
        .filter(e -> e.getLevel().isGreaterOrEqual(level))
        .map(LogEvents::text)
        .toList();
  }

  // --- bytes ---

  @Test
  void servesTheExactBytesWithTheHeaders() throws Exception {
    byte[] bytes = "{\"b\": 2, \"a\":1}\n".getBytes(StandardCharsets.UTF_8);
    Sha256 digest = seed("profile", "urn:p", bytes, "application/vnd.off.profile+json");

    HttpResponse<byte[]> response =
        send("GET", "/artifacts/sha256/" + hex(digest), "Accept-Encoding", "gzip, br");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(bytes);
    var h = response.headers();
    assertThat(h.firstValue("Content-Type")).hasValue("application/vnd.off.profile+json");
    assertThat(h.firstValue("Content-Length")).hasValue(String.valueOf(bytes.length));
    assertThat(h.firstValue("ETag")).hasValue("\"" + hex(digest) + "\"");
    assertThat(h.firstValue("Repr-Digest")).hasValue("sha-256=:" + digest.base64() + ":");
    assertThat(h.firstValue("Cache-Control")).hasValue(IMMUTABLE);
    assertThat(h.firstValue("X-Content-Type-Options")).hasValue("nosniff");
    assertThat(h.firstValue("Content-Security-Policy")).hasValue("sandbox; default-src 'none'");
    assertThat(h.firstValue("Accept-Ranges")).hasValue("none");
    assertThat(h.firstValue("Content-Encoding")).isEmpty();
  }

  @Test
  void streamsLargeBlobsExactly() throws Exception {
    byte[] bytes = new byte[5 * 1024 * 1024 + 3];
    new Random(42).nextBytes(bytes);
    Sha256 digest = seed("evidence", null, bytes, "application/octet-stream");

    HttpResponse<byte[]> response =
        send("GET", "/artifacts/sha256/" + hex(digest), "Accept-Encoding", "gzip");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(Sha256.of(response.body())).isEqualTo(digest);
    assertThat(response.headers().firstValue("Content-Length"))
        .hasValue(String.valueOf(bytes.length));
    assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
    assertThat(blobStore.openStreams.get()).isZero();
  }

  @Test
  void headHasTheSameHeadersAndNoBody() throws Exception {
    Sha256 digest = seed("schema", "urn:s", "schema");
    HttpResponse<byte[]> get = send("GET", "/artifacts/sha256/" + hex(digest));
    HttpResponse<byte[]> head = send("HEAD", "/artifacts/sha256/" + hex(digest));

    assertThat(head.statusCode()).isEqualTo(200);
    assertThat(head.body()).isEmpty();
    for (String name :
        List.of(
            "Content-Type",
            "Content-Length",
            "ETag",
            "Repr-Digest",
            "Cache-Control",
            "X-Content-Type-Options",
            "Content-Security-Policy",
            "Accept-Ranges")) {
      assertThat(head.headers().firstValue(name))
          .as(name)
          .isEqualTo(get.headers().firstValue(name));
    }
  }

  @Test
  void answers304OnAMatchingEtag() throws Exception {
    Sha256 digest = seed("report", "urn:r", "report");
    String etag = "\"" + hex(digest) + "\"";

    for (String header : List.of(etag, "W/" + etag, "\"other\", " + etag, "*")) {
      HttpResponse<byte[]> response =
          send("GET", "/artifacts/sha256/" + hex(digest), "If-None-Match", header);
      assertThat(response.statusCode()).as(header).isEqualTo(304);
      assertThat(response.body()).isEmpty();
      assertThat(response.headers().firstValue("ETag")).hasValue(etag);
    }
    assertThat(send("HEAD", "/artifacts/sha256/" + hex(digest), "If-None-Match", etag).statusCode())
        .isEqualTo(304);

    HttpResponse<byte[]> other =
        send(
            "GET",
            "/artifacts/sha256/" + hex(digest),
            "If-None-Match",
            "\"" + "0".repeat(64) + "\"");
    assertThat(other.statusCode()).isEqualTo(200);
    assertThat(other.body()).isEqualTo("report".getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void ignoresRange() throws Exception {
    Sha256 digest = seed("codelist", "urn:c", "0123456789");
    HttpResponse<byte[]> response =
        send("GET", "/artifacts/sha256/" + hex(digest), "Range", "bytes=0-3");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("0123456789");
    assertThat(response.headers().firstValue("Content-Range")).isEmpty();
  }

  @Test
  void servesAnEmptyArtifact() throws Exception {
    Sha256 digest = seed("evidence", null, new byte[0], "text/plain");
    HttpResponse<byte[]> response = send("GET", "/artifacts/sha256/" + hex(digest));
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEmpty();
    assertThat(response.headers().firstValue("Content-Length")).hasValue("0");
    assertThat(hex(digest)).startsWith("e3b0c442");
  }

  @Test
  void answers404ForAnUnknownDigest() throws Exception {
    String unknown = "a".repeat(64);
    assertProblem(send("GET", "/artifacts/sha256/" + unknown), 404, "ARTIFACT_NOT_FOUND");
    HttpResponse<byte[]> head = send("HEAD", "/artifacts/sha256/" + unknown);
    assertProblem(head, 404, "ARTIFACT_NOT_FOUND");
    assertThat(head.body()).isEmpty();
  }

  @Test
  void answers400ForAMalformedDigest() throws Exception {
    Sha256 digest = seed("report", "urn:r", "x");
    String upper = hex(digest).toUpperCase(java.util.Locale.ROOT);
    assertProblem(send("GET", "/artifacts/sha256/" + upper), 400, "INVALID_DIGEST");
    assertProblem(send("GET", "/artifacts/sha256/abc"), 400, "INVALID_DIGEST");
    assertProblem(send("HEAD", "/artifacts/sha256/abc"), 400, "INVALID_DIGEST");
  }

  @Test
  void answers503WhenTheBlobStoreIsUnavailable() throws Exception {
    Sha256 blob = seed("evidence", null, "evidence".getBytes(StandardCharsets.UTF_8), "text/plain");
    Sha256 report = seed("report", "urn:r", "report");
    blobStore.unavailable = true;

    HttpResponse<byte[]> get = send("GET", "/artifacts/sha256/" + hex(blob));
    assertProblem(get, 503, "BLOB_STORE_UNAVAILABLE");
    assertThat(get.headers().firstValue("Retry-After")).hasValue("10");
    HttpResponse<byte[]> head = send("HEAD", "/artifacts/sha256/" + hex(blob));
    assertProblem(head, 503, "BLOB_STORE_UNAVAILABLE");
    assertThat(head.headers().firstValue("Retry-After")).isPresent();
    assertThat(logLines(Level.WARN)).anyMatch(l -> l.startsWith("blob_store.unavailable"));

    // Everything that does not need the blob store keeps working
    assertThat(send("GET", "/artifacts/sha256/" + hex(report)).statusCode()).isEqualTo(200);
    assertThat(send("GET", "/v1/artifacts/sha256/" + hex(blob)).statusCode()).isEqualTo(200);
    assertThat(
            send("GET", "/artifacts/sha256/" + hex(blob), "If-None-Match", "\"" + hex(blob) + "\"")
                .statusCode())
        .isEqualTo(304);
  }

  @Test
  void logsCredentialProblemsAtErrorLevel() throws Exception {
    Sha256 blob = seed("method", "urn:m", "method");
    blobStore.unavailable = true;
    blobStore.configurationProblem = true;

    assertProblem(send("GET", "/artifacts/sha256/" + hex(blob)), 503, "BLOB_STORE_UNAVAILABLE");
    assertThat(logLines(Level.ERROR))
        .containsExactly(
            "blob_store.unavailable error="
                + BlobStoreUnavailableException.class.getName()
                + " cause=S3 error AccessDenied (HTTP 403)");
  }

  @Test
  void answers500WhenTheObjectIsMissing() throws Exception {
    Sha256 blob = seed("configuration", "urn:cfg", "configuration");
    Files.delete(blobs.resolve("sha256").resolve(hex(blob)));

    assertProblem(send("GET", "/artifacts/sha256/" + hex(blob)), 500, "ARTIFACT_BYTES_MISSING");
    assertProblem(send("HEAD", "/artifacts/sha256/" + hex(blob)), 500, "ARTIFACT_BYTES_MISSING");
    assertThat(logLines(Level.ERROR))
        .contains(
            "artifact.bytes_missing digest="
                + hex(blob)
                + " error="
                + BlobNotFoundException.class.getName());
  }

  @Test
  void aDisconnectingClientReleasesTheStream() throws Exception {
    byte[] bytes = new byte[8 * 1024 * 1024];
    new Random(1).nextBytes(bytes);
    Sha256 digest = seed("evidence", null, bytes, "application/octet-stream");

    try (Socket socket = new Socket(java.net.InetAddress.getLoopbackAddress(), app.port())) {
      OutputStream out = socket.getOutputStream();
      out.write(
          ("GET /artifacts/sha256/" + hex(digest) + " HTTP/1.1\r\nHost: x\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      out.flush();
      InputStream in = socket.getInputStream();
      assertThat(in.readNBytes(1024)).hasSize(1024);
    }
    for (int i = 0; i < 100 && blobStore.openStreams.get() > 0; i++) {
      Thread.sleep(50);
    }
    assertThat(blobStore.openStreams.get()).isZero();
    assertThat(logLines(Level.INFO)).isEmpty();
    assertThat(send("GET", "/artifacts/sha256/" + hex(digest)).statusCode()).isEqualTo(200);
  }

  // --- resolve ---

  @Test
  void resolvesAHeldPairWith308() throws Exception {
    Sha256 digest = seed("profile", "https://example.org/p", "p1");

    HttpResponse<byte[]> response =
        send("GET", "/v1/artifacts/resolve?id=https%3A%2F%2Fexample.org%2Fp&digest=" + hex(digest));

    assertThat(response.statusCode()).isEqualTo(308);
    assertThat(response.headers().firstValue("Location"))
        .hasValue("/artifacts/sha256/" + hex(digest));
    assertThat(response.headers().firstValue("Cache-Control")).hasValue(IMMUTABLE);
    // Unencoded reserved characters work too
    assertThat(
            send("GET", "/v1/artifacts/resolve?digest=" + hex(digest) + "&id=https://example.org/p")
                .statusCode())
        .isEqualTo(308);
  }

  @Test
  void resolvesWithAbsoluteUrlsFromThePublicBaseUrl() throws Exception {
    Sha256 digest = seed("profile", "urn:p", "p1");
    Javalin other = start(PublicUrls.of("https://catalogue.example.org/"));
    try {
      HttpResponse<byte[]> response =
          send(other, "GET", "/v1/artifacts/resolve?id=urn:p&digest=" + hex(digest));
      assertThat(response.headers().firstValue("Location"))
          .hasValue("https://catalogue.example.org/artifacts/sha256/" + hex(digest));
      JsonNode metadata = json(send(other, "GET", "/v1/artifacts/sha256/" + hex(digest)));
      assertThat(metadata.path("href").asString())
          .isEqualTo("https://catalogue.example.org/artifacts/sha256/" + hex(digest));
    } finally {
      other.stop();
    }
  }

  @Test
  void comparesPercentEncodedIdsExactly() throws Exception {
    String id = "https://example.org/a?b=c&d=e+f#g";
    Sha256 digest = seed("definition", id, "d");
    String encoded = PublicUrls.encode(id);

    assertThat(
            send("GET", "/v1/artifacts/resolve?id=" + encoded + "&digest=" + hex(digest))
                .statusCode())
        .isEqualTo(308);
    // A different decoded value ("+" is a plus sign, %20 a space) is not the same id
    String other = encoded.replace("%2B", "%2b").replace("e%2Bf", "e");
    assertThat(
            send("GET", "/v1/artifacts/resolve?id=" + other + "&digest=" + hex(digest))
                .statusCode())
        .isEqualTo(308);
    assertProblem(
        send(
            "GET",
            "/v1/artifacts/resolve?id=" + encoded.replace("%2B", "%20") + "&digest=" + hex(digest)),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=https%3A%2F%2Fexample.org%2FA&digest=" + hex(digest)),
        404,
        "ARTIFACT_NOT_FOUND");
  }

  @Test
  void answers404ForPairsThatAreNotHeld() throws Exception {
    Sha256 a = seed("profile", "urn:a", "a");
    Sha256 b = seed("profile", "urn:b", "b");
    Sha256 evidence = seed("evidence", null, "ev".getBytes(StandardCharsets.UTF_8), "text/plain");

    for (String query :
        List.of(
            "id=urn:b&digest=" + hex(a),
            "id=urn:a&digest=" + hex(b),
            "id=urn:a&digest=" + hex(evidence),
            "id=urn:unknown&digest=" + "c".repeat(64))) {
      assertProblem(send("GET", "/v1/artifacts/resolve?" + query), 404, "ARTIFACT_NOT_FOUND");
    }
  }

  @Test
  void answers400ForInvalidResolveParameters() throws Exception {
    String digest = "a".repeat(64);
    assertProblem(send("GET", "/v1/artifacts/resolve?digest=" + digest), 400, "MISSING_PARAMETER");
    assertProblem(send("GET", "/v1/artifacts/resolve?id=urn:a"), 400, "MISSING_PARAMETER");
    assertProblem(send("GET", "/v1/artifacts/resolve"), 400, "MISSING_PARAMETER");
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=relative&digest=" + digest),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=urn:" + "a".repeat(2045) + "&digest=" + digest),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=urn:a&id=urn:b&digest=" + digest),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        send(
            "GET",
            "/v1/artifacts/resolve?id=urn:a&digest=" + digest.toUpperCase(java.util.Locale.ROOT)),
        400,
        "INVALID_DIGEST");
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=urn:a&digest=sha-256:" + digest),
        400,
        "INVALID_DIGEST");
    // The longest id is accepted
    assertProblem(
        send("GET", "/v1/artifacts/resolve?id=urn:" + "a".repeat(2044) + "&digest=" + digest),
        404,
        "ARTIFACT_NOT_FOUND");
  }

  // --- metadata ---

  @Test
  void servesTheMetadataOfADigest() throws Exception {
    Sha256 digest = seed("schema", "urn:z", "schema");
    seed("schema", "urn:a", "schema");

    HttpResponse<byte[]> response = send("GET", "/v1/artifacts/sha256/" + hex(digest));

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .get()
        .asString()
        .startsWith("application/json");
    JsonNode body = json(response);
    assertThat(body.path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    assertThat(body.path("digest").path("value").asString()).isEqualTo(hex(digest));
    assertThat(body.path("size").asLong()).isEqualTo(6);
    assertThat(body.path("mediaType").asString()).isEqualTo("application/json");
    assertThat(body.path("artifactType").asString()).isEqualTo("schema");
    assertThat(body.path("storedAt").asString()).isEqualTo("2026-12-06T12:00:00Z");
    assertThat(body.path("ids").valueStream().map(JsonNode::asString).toList())
        .containsExactly("urn:a", "urn:z");
    assertThat(body.path("idsTruncated").asBoolean()).isFalse();
    assertThat(body.path("href").asString()).isEqualTo("/artifacts/sha256/" + hex(digest));
  }

  @Test
  void evidenceHasNoIds() throws Exception {
    Sha256 digest = seed("evidence", null, "ev".getBytes(StandardCharsets.UTF_8), "text/plain");
    JsonNode body = json(send("GET", "/v1/artifacts/sha256/" + hex(digest)));
    assertThat(body.path("ids").isEmpty()).isTrue();
    assertThat(body.path("idsTruncated").asBoolean()).isFalse();
    assertThat(body.path("artifactType").asString()).isEqualTo("evidence");
  }

  @Test
  void listsTheFirst100IdsOfADigest() throws Exception {
    Sha256 digest = null;
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 101; i++) {
      String id = String.format(java.util.Locale.ROOT, "urn:id:%03d", i);
      ids.add(id);
      digest = seed("report", id, "many ids");
    }
    JsonNode body =
        json(send("GET", "/v1/artifacts/sha256/" + hex(java.util.Objects.requireNonNull(digest))));
    assertThat(body.path("ids").valueStream().map(JsonNode::asString).toList())
        .containsExactlyElementsOf(ids.subList(0, 100));
    assertThat(body.path("idsTruncated").asBoolean()).isTrue();
  }

  @Test
  void showsThePublisherLabelButNeverTheSub() throws Exception {
    Publisher alice = new Publisher("alice-private-sub", "Alice Labs");
    Publisher bob = new Publisher("bob-private-sub", null);
    byte[] bytes = "{\"labelled\":1}".getBytes(StandardCharsets.UTF_8);
    Sha256 digest =
        store
            .store(
                alice,
                new StoreRequest("profile", "application/json", "urn:label:a", null),
                new ByteArrayInputStream(bytes))
            .digest();
    store.store(
        bob,
        new StoreRequest("profile", "application/json", "urn:label:b", null),
        new ByteArrayInputStream(bytes));
    Sha256 unlabelled =
        store
            .store(
                bob,
                new StoreRequest("profile", "application/json", "urn:label:b", null),
                new ByteArrayInputStream("{\"plain\":1}".getBytes(StandardCharsets.UTF_8)))
            .digest();

    HttpResponse<byte[]> metadata = send("GET", "/v1/artifacts/sha256/" + hex(digest));
    assertThat(json(metadata).path("publisherLabel").asString()).isEqualTo("Alice Labs");
    assertThat(json(send("GET", "/v1/artifacts/sha256/" + hex(unlabelled))).has("publisherLabel"))
        .isFalse();

    JsonNode a = json(send("GET", "/v1/artifacts?id=urn:label:a"));
    assertThat(a.path("items").get(0).path("publisherLabel").asString()).isEqualTo("Alice Labs");
    HttpResponse<byte[]> b = send("GET", "/v1/artifacts?id=urn:label:b");
    // The pair label: Bob added the pair without a label, although Alice stored the digest
    assertThat(json(b).path("items").valueStream().map(item -> item.has("publisherLabel")).toList())
        .containsExactly(false, false);

    for (HttpResponse<byte[]> response : List.of(metadata, b)) {
      assertThat(new String(response.body(), StandardCharsets.UTF_8))
          .doesNotContain("private-sub")
          .doesNotContain("\"sub\"");
    }
  }

  @Test
  void answers404And400ForMetadata() throws Exception {
    assertProblem(send("GET", "/v1/artifacts/sha256/" + "b".repeat(64)), 404, "ARTIFACT_NOT_FOUND");
    assertProblem(send("GET", "/v1/artifacts/sha256/" + "B".repeat(64)), 400, "INVALID_DIGEST");
  }

  // --- versions ---

  @Test
  void pagesTheVersionsOfAnId() throws Exception {
    String id = "https://example.org/profiles/x";
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      ArtifactStore timed =
          new ArtifactStore(
              pool,
              blobStore,
              Clock.fixed(Instant.parse("2026-12-06T12:00:00Z").plusSeconds(i), ZoneOffset.UTC),
              temp);
      expected.add(
          timed
              .store(
                  PUBLISHER,
                  new StoreRequest("profile", "application/json", id, null),
                  new ByteArrayInputStream(("v" + i).getBytes(StandardCharsets.UTF_8)))
              .digest()
              .hex());
    }

    List<String> seen = new ArrayList<>();
    String next = "/v1/artifacts?id=" + PublicUrls.encode(id) + "&limit=2";
    int pages = 0;
    while (next != null) {
      HttpResponse<byte[]> response = send("GET", next);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      for (JsonNode item : body.path("items")) {
        assertThat(item.path("id").asString()).isEqualTo(id);
        assertThat(item.path("artifactType").asString()).isEqualTo("profile");
        assertThat(item.path("mediaType").asString()).isEqualTo("application/json");
        assertThat(item.path("size").asLong()).isEqualTo(2);
        assertThat(item.path("href").asString())
            .isEqualTo("/artifacts/sha256/" + item.path("digest").path("value").asString());
        seen.add(item.path("digest").path("value").asString());
      }
      String nextField = body.path("next").isMissingNode() ? null : body.path("next").asString();
      var link = response.headers().firstValue("Link");
      if (nextField == null) {
        assertThat(link).isEmpty();
      } else {
        assertThat(link).hasValue("<" + nextField + ">; rel=\"next\"");
      }
      next = nextField;
      pages++;
    }
    assertThat(pages).isEqualTo(3);
    assertThat(seen).containsExactlyElementsOf(expected);
  }

  @Test
  void listsNothingForAnUnknownId() throws Exception {
    HttpResponse<byte[]> response = send("GET", "/v1/artifacts?id=urn:unknown");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json(response).path("items").isEmpty()).isTrue();
    assertThat(json(response).has("next")).isFalse();
    assertThat(response.headers().firstValue("Link")).isEmpty();
  }

  @Test
  void answers400ForInvalidVersionsParameters() throws Exception {
    seed("profile", "urn:a", "a");
    seed("profile", "urn:a", "b");
    String cursorOfA = json(send("GET", "/v1/artifacts?id=urn:a&limit=1")).path("next").asString();
    String cursor = cursorOfA.substring(cursorOfA.indexOf("cursor=") + 7);

    assertProblem(send("GET", "/v1/artifacts"), 400, "MISSING_PARAMETER");
    assertProblem(send("GET", "/v1/artifacts?id=no-scheme"), 400, "INVALID_ARTIFACT_ID");
    for (String limit : List.of("0", "1001", "-1", "abc", "1.5", "99999")) {
      assertProblem(send("GET", "/v1/artifacts?id=urn:a&limit=" + limit), 400, "INVALID_LIMIT");
    }
    assertProblem(send("GET", "/v1/artifacts?id=urn:a&limit=1&limit=2"), 400, "INVALID_LIMIT");
    assertProblem(send("GET", "/v1/artifacts?id=urn:a&cursor=garbage"), 400, "INVALID_CURSOR");
    assertProblem(send("GET", "/v1/artifacts?id=urn:a&cursor="), 400, "INVALID_CURSOR");
    assertProblem(send("GET", "/v1/artifacts?id=urn:b&cursor=" + cursor), 400, "INVALID_CURSOR");
    assertThat(send("GET", "/v1/artifacts?id=urn:a&limit=1000").statusCode()).isEqualTo(200);
    assertThat(send("GET", "/v1/artifacts?id=urn:a&cursor=" + cursor).statusCode()).isEqualTo(200);
  }

  @Test
  void unexpectedErrorsAreInternalErrorsWithoutDetails() throws Exception {
    pool.close();
    HttpResponse<byte[]> response = send("GET", "/v1/artifacts/sha256/" + "c".repeat(64));
    assertProblem(response, 500, "INTERNAL_ERROR");
    assertThat(new String(response.body(), StandardCharsets.UTF_8))
        .doesNotContain("jdbc")
        .doesNotContain("localhost")
        .doesNotContain("Hikari");
  }
}
