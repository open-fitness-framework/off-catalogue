package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** POST /v1/artifacts in the process, against embedded PostgreSQL and the file blob store. */
class UploadRoutesTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());
  private static final String ID = "https://example.org/schemas/a";

  /** Small limits so that the tests send small bodies: configuration 64 bytes. */
  private static final long CONFIG_LIMIT = 64;

  private static EmbeddedPostgres postgres;
  private static int databases;
  private static TestGateway gateway;
  private static int jwksPort;

  @TempDir Path blobs;
  @TempDir Path work;

  private Path temp;
  private HikariDataSource pool;
  private SwitchableBlobStore blobStore;
  private ArtifactStore store;
  private JwksCache cache;
  private Authenticator authenticator;
  private Javalin app;
  private ListAppender<ILoggingEvent> logs;

  @BeforeAll
  static void startServices() throws Exception {
    postgres = EmbeddedPostgres.builder().start();
    gateway = new TestGateway();
    jwksPort = gateway.start("127.0.0.1", 0);
    gateway.serve(gateway.jwks(TestGateway.EC_KID, TestGateway.RSA_KID));
  }

  @AfterAll
  static void stopServices() throws IOException {
    gateway.close();
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    String name = "upload_" + ++databases;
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
    temp = work.resolve("tmp");
    store =
        new ArtifactStore(
            pool,
            blobStore,
            Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC),
            temp);
    URI jwks = URI.create("http://127.0.0.1:" + jwksPort + "/jwks.json");
    GatewaySettings settings =
        new GatewaySettings(ISS, AUD, jwks, "roles", "ofc:publish", "name", Duration.ofHours(1));
    SafeFetcher fetcher =
        new SafeFetcher(new FetchPolicy(Set.of("127.0.0.1"), 65536, Duration.ofSeconds(2)));
    cache =
        new JwksCache(
            () -> fetcher.fetch(jwks, true),
            FetchPolicy.describe(jwks),
            "gateway",
            Clock.systemUTC(),
            JwksCache.Settings.withMaxAge(settings.jwksMaxAge()));
    authenticator =
        Authenticator.gateway(new TokenVerifier(settings, cache::find), Clock.systemUTC());
    app = start(settings(4), CatalogueServer.IDLE_TIMEOUT, authenticator);
    logs = new ListAppender<>();
    logs.start();
    root().addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    root().detachAppender(logs);
    app.stop();
    cache.close();
    pool.close();
  }

  private static Logger root() {
    return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
  }

  private static UploadSettings settings(int concurrency) {
    UploadSettings defaults = UploadSettings.defaults();
    Map<ArtifactType, Long> limits = new EnumMap<>(defaults.maxBytes());
    limits.put(ArtifactType.CONFIGURATION, CONFIG_LIMIT);
    return new UploadSettings(limits, defaults.mediaTypes(), concurrency);
  }

  private Javalin start(UploadSettings settings, Duration idle, Authenticator auth) {
    ArtifactRoutes artifacts = new ArtifactRoutes(store, PublicUrls.relative());
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, PublicUrls.relative(), auth, settings);
    return CatalogueServer.create(
            "127.0.0.1",
            0,
            () -> true,
            OpenApiDocument.load(),
            routes -> {
              artifacts.register(routes);
              uploads.register(routes);
            },
            idle)
        .start();
  }

  // --- helpers ---

  private static String token(String sub, boolean publisher) {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, sub);
    if (publisher) {
      claims.put("roles", List.of("ofc:publish"));
    }
    claims.put("name", "Lab " + sub);
    return gateway.es256(claims);
  }

  private static String query(String type, @Nullable String id) {
    return "/v1/artifacts?artifactType="
        + type
        + (id == null ? "" : "&id=" + URLEncoder.encode(id, StandardCharsets.UTF_8));
  }

  private HttpResponse<byte[]> post(Javalin server, String path, byte[] body, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    if (headers.length > 0) {
      builder.headers(headers);
    }
    return validated("POST", path, CLIENT.send(builder.build(), ofBytes()));
  }

  private static HttpResponse.BodyHandler<byte[]> ofBytes() {
    return HttpResponse.BodyHandlers.ofByteArray();
  }

  private static HttpResponse<byte[]> validated(
      String method, String path, HttpResponse<byte[]> response) {
    List<String> errors =
        CONTRACT.validate(
            method,
            URI.create(path).getRawPath(),
            response.statusCode(),
            response.headers(),
            response.body());
    assertThat(errors).as("OpenAPI contract of %s %s", method, path).isEmpty();
    return response;
  }

  private HttpResponse<byte[]> upload(
      String sub, String type, @Nullable String id, byte[] body, String mediaType, String... more)
      throws IOException, InterruptedException {
    List<String> headers = new ArrayList<>();
    headers.add("Authorization");
    headers.add("Bearer " + token(sub, true));
    headers.add("Content-Type");
    headers.add(mediaType);
    headers.addAll(List.of(more));
    return post(app, query(type, id), body, headers.toArray(String[]::new));
  }

  private HttpResponse<byte[]> upload(String type, @Nullable String id, String body)
      throws IOException, InterruptedException {
    return upload(
        "publisher-1", type, id, body.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  private HttpResponse<byte[]> get(String path) throws IOException, InterruptedException {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(10))
            .build(),
        ofBytes());
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(response.body());
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
    assertThat(json(response).path("code").asString()).isEqualTo(code);
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static String contentDigest(byte[] bytes) throws Exception {
    return "sha-256=:"
        + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        + ":";
  }

  private long artifactRows() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        var rs = s.executeQuery("SELECT count(*) FROM artifact")) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private long blobFiles() throws IOException {
    try (Stream<Path> files = Files.walk(blobs)) {
      return files
          .filter(Files::isRegularFile)
          .filter(p -> p.toString().contains("sha256"))
          .count();
    }
  }

  private void assertNoTemporaryFiles() throws IOException {
    if (Files.isDirectory(temp)) {
      try (Stream<Path> files = Files.list(temp)) {
        assertThat(files.toList()).isEmpty();
      }
    }
  }

  private List<String> logLines() {
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  private List<String> logLines(Level level) {
    return logs.list.stream()
        .filter(e -> e.getLevel().equals(level))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  /** Opens a raw HTTP/1.1 connection, sends the head and returns the socket. */
  private Socket rawUpload(Javalin server, String path, String... headerLines) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(20_000);
    StringBuilder head = new StringBuilder("POST " + path + " HTTP/1.1\r\nHost: localhost\r\n");
    for (String line : headerLines) {
      head.append(line).append("\r\n");
    }
    head.append("\r\n");
    socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.US_ASCII));
    socket.getOutputStream().flush();
    return socket;
  }

  /** Reads one status line (and the head behind it) from the socket. */
  private static String readHead(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int matched = 0;
    while (matched < 4) {
      int b = in.read();
      if (b < 0) {
        break;
      }
      out.write(b);
      matched = (b == "\r\n\r\n".charAt(matched)) ? matched + 1 : (b == '\r' ? 1 : 0);
    }
    return out.toString(StandardCharsets.US_ASCII);
  }

  // --- AC-1, AC-2, EC-1, EC-6: upload, re-upload, new id ---

  @ParameterizedTest
  @ValueSource(
      strings = {"method", "schema", "schema-bundle", "codelist", "configuration", "evidence"})
  void uploadsEachTypeAndServesTheExactBytes(String type) throws Exception {
    byte[] body = ("{\"type\":\"" + type + "\"}").getBytes(StandardCharsets.UTF_8);
    String id = type.equals("evidence") ? null : "https://example.org/" + type + "/1";
    String hex = sha256(body);

    HttpResponse<byte[]> response =
        upload("publisher-1", type, id, body, "application/JSON; charset=utf-8");

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.headers().firstValue("Location")).hasValue("/v1/artifacts/sha256/" + hex);
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    JsonNode metadata = json(response);
    assertThat(metadata.path("digest").path("value").asString()).isEqualTo(hex);
    assertThat(metadata.path("artifactType").asString()).isEqualTo(type);
    assertThat(metadata.path("mediaType").asString()).isEqualTo("application/JSON; charset=utf-8");
    assertThat(metadata.path("size").asLong()).isEqualTo(body.length);
    assertThat(metadata.path("publisherLabel").asString()).isEqualTo("Lab publisher-1");
    assertThat(metadata.path("href").asString()).isEqualTo("/artifacts/sha256/" + hex);
    assertThat(metadata.toString()).isEqualTo(json(get("/v1/artifacts/sha256/" + hex)).toString());
    HttpResponse<byte[]> bytes = get("/artifacts/sha256/" + hex);
    assertThat(bytes.body()).isEqualTo(body);
    // Jetty's servlet response writes its own spelling of the recorded media type (PROJ-4)
    assertThat(bytes.headers().firstValue("Content-Type").orElseThrow())
        .isEqualToIgnoringCase("application/json;charset=utf-8");
    assertThat(logLines())
        .anyMatch(l ->
            l.equals(
                "artifact.uploaded digest="
                    + hex
                    + " artifactType="
                    + type
                    + " size="
                    + body.length
                    + " outcome=stored publisher=\"publisher-1\""));
  }

  @Test
  void anIdenticalReUploadIs200AndANewIdIs201() throws Exception {
    HttpResponse<byte[]> first = upload("schema", ID, "{\"a\":1}");
    HttpResponse<byte[]> again = upload("schema", ID, "{\"a\":1}");
    HttpResponse<byte[]> newId = upload("schema", ID + "-copy", "{\"a\":1}");
    HttpResponse<byte[]> newIdAgain = upload("schema", ID + "-copy", "{\"a\":1}");

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(again.headers().firstValue("Location"))
        .isEqualTo(first.headers().firstValue("Location"));
    assertThat(json(again)).isEqualTo(json(first));
    assertThat(newId.statusCode()).isEqualTo(201);
    assertThat(json(newId).path("ids").valueStream().map(JsonNode::asString).toList())
        .containsExactly(ID, ID + "-copy");
    assertThat(newIdAgain.statusCode()).isEqualTo(200);
    assertThat(artifactRows()).isEqualTo(1);
    assertThat(logLines())
        .anyMatch(l -> l.contains("outcome=id_added"))
        .anyMatch(l -> l.contains("outcome=unchanged"));
  }

  @Test
  void evidenceAgainAndAnEmptyBodyAreStoredOnce() throws Exception {
    HttpResponse<byte[]> empty = upload("publisher-1", "evidence", null, new byte[0], "text/plain");
    HttpResponse<byte[]> emptyAgain =
        upload("publisher-2", "evidence", null, new byte[0], "text/plain");

    assertThat(empty.statusCode()).isEqualTo(201);
    assertThat(json(empty).path("digest").path("value").asString())
        .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    assertThat(emptyAgain.statusCode()).isEqualTo(200);
    assertThat(json(emptyAgain).path("ids").size()).isZero();
    assertThat(blobFiles()).isEqualTo(1);
  }

  @Test
  void anIdWithPercentEncodingIsDecodedAndComparedExactly() throws Exception {
    String encoded = "urn:example:a+b%252Fc%20%C3%A4";
    HttpResponse<byte[]> response =
        post(
            app,
            "/v1/artifacts?artifactType=codelist&id=" + encoded,
            "x".getBytes(StandardCharsets.UTF_8),
            "Authorization",
            "Bearer " + token("publisher-1", true),
            "Content-Type",
            "text/csv");

    // Non-ASCII is not allowed in ids (RFC 3986 characters only)
    assertProblem(response, 400, "INVALID_ARTIFACT_ID");

    HttpResponse<byte[]> ok =
        post(
            app,
            "/v1/artifacts?artifactType=codelist&id=urn:example:a+b%252Fc",
            "x".getBytes(StandardCharsets.UTF_8),
            "Authorization",
            "Bearer " + token("publisher-1", true),
            "Content-Type",
            "text/csv");
    assertThat(ok.statusCode()).isEqualTo(201);
    assertThat(json(ok).path("ids").get(0).asString()).isEqualTo("urn:example:a+b%2Fc");
  }

  // --- AC-3, AC-5: parameters ---

  @Test
  void refusesInvalidParametersWith400() throws Exception {
    assertProblem(upload("evidence", ID, "{}"), 400, "ID_NOT_ALLOWED");
    assertProblem(upload("schema", null, "{}"), 400, "MISSING_PARAMETER");
    assertProblem(upload("schema", "not a uri", "{}"), 400, "INVALID_ARTIFACT_ID");
    assertProblem(
        upload("schema", "https://e.org/" + "a".repeat(2040), "{}"), 400, "INVALID_ARTIFACT_ID");
    assertProblem(
        post(
            app,
            "/v1/artifacts?artifactType=schema&id=urn:a&id=urn:b",
            new byte[1],
            "Authorization",
            "Bearer " + token("p", true),
            "Content-Type",
            "application/json"),
        400,
        "INVALID_ARTIFACT_ID");
    assertProblem(
        post(
            app,
            "/v1/artifacts?id=urn:a",
            new byte[1],
            "Authorization",
            "Bearer " + token("p", true),
            "Content-Type",
            "application/json"),
        400,
        "MISSING_PARAMETER");
    assertProblem(
        post(
            app,
            "/v1/artifacts?artifactType=schema&artifactType=schema&id=urn:a",
            new byte[1],
            "Authorization",
            "Bearer " + token("p", true),
            "Content-Type",
            "application/json"),
        400,
        "INVALID_ARTIFACT_TYPE");
    assertProblem(upload("picture", null, "{}"), 400, "INVALID_ARTIFACT_TYPE");
    assertProblem(upload("Schema", ID, "{}"), 400, "INVALID_ARTIFACT_TYPE");
    assertThat(artifactRows()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"report", "profile", "definition"})
  void refusesTheDatabaseTypesWith422(String type) throws Exception {
    assertProblem(upload(type, ID, "{}"), 422, "ARTIFACT_TYPE_NOT_ACCEPTED");
    assertThat(artifactRows()).isZero();
  }

  // --- AC-4, EC-9: Content-Digest ---

  @Test
  void checksTheContentDigest() throws Exception {
    byte[] body = "{\"d\":1}".getBytes(StandardCharsets.UTF_8);
    String good = contentDigest(body);
    String bad = contentDigest("other".getBytes(StandardCharsets.UTF_8));

    assertProblem(
        upload("p", "evidence", null, body, "application/json", "Content-Digest", bad),
        422,
        "DIGEST_MISMATCH");
    assertThat(artifactRows()).isZero();
    assertThat(blobFiles()).isZero();
    assertNoTemporaryFiles();
    assertProblem(
        upload("p", "evidence", null, body, "application/json", "Content-Digest", "sha-256=abc"),
        400,
        "INVALID_CONTENT_DIGEST");
    assertProblem(
        upload("p", "evidence", null, body, "application/json", "Content-Digest", "sha-256=:AAAA:"),
        400,
        "INVALID_CONTENT_DIGEST");
    assertProblem(
        upload("p", "evidence", null, body, "application/json", "Content-Digest", "%%%"),
        400,
        "INVALID_CONTENT_DIGEST");
    assertThat(
            upload(
                    "p",
                    "evidence",
                    null,
                    body,
                    "application/json",
                    "Content-Digest",
                    "sha-512=:AAAA:, unixsum=12")
                .statusCode())
        .isEqualTo(201);
    assertThat(
            upload(
                    "p",
                    "evidence",
                    null,
                    body,
                    "application/json",
                    "Content-Digest",
                    "sha-512=:AAAA:, " + good)
                .statusCode())
        .isEqualTo(200);
  }

  // --- AC-6: gateway and role ---

  @Test
  void refusesCallersWithoutValidTokenOrRole() throws Exception {
    byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
    assertProblem(
        post(app, query("schema", ID), body, "Content-Type", "application/json"),
        401,
        "AUTHENTICATION_FAILED");
    assertProblem(
        post(
            app,
            query("schema", ID),
            body,
            "Authorization",
            "Bearer x.y.z",
            "Content-Type",
            "application/json"),
        401,
        "AUTHENTICATION_FAILED");
    HttpResponse<byte[]> noRole =
        post(
            app,
            query("schema", ID),
            body,
            "Authorization",
            "Bearer " + token("reader", false),
            "Content-Type",
            "application/json");
    assertProblem(noRole, 403, "PUBLISHER_ROLE_REQUIRED");
    assertThat(artifactRows()).isZero();
    assertThat(logLines())
        .contains("artifact.upload_rejected code=AUTHENTICATION_FAILED")
        .contains("artifact.upload_rejected code=PUBLISHER_ROLE_REQUIRED publisher=\"reader\"");

    Javalin off = start(settings(4), CatalogueServer.IDLE_TIMEOUT, Authenticator.notConfigured());
    try {
      HttpResponse<byte[]> response =
          post(off, query("schema", ID), body, "Content-Type", "application/json");
      assertProblem(response, 503, "GATEWAY_NOT_CONFIGURED");
      assertThat(response.headers().firstValue("Retry-After")).isEmpty();
    } finally {
      off.stop();
    }
  }

  @Test
  void anUnavailableGatewayJwksIs503WithRetryAfter() throws Exception {
    gateway.serve("not json");
    URI jwks = URI.create("http://127.0.0.1:" + jwksPort + "/jwks.json");
    GatewaySettings settings =
        new GatewaySettings(ISS, AUD, jwks, "roles", "ofc:publish", "name", Duration.ofHours(1));
    SafeFetcher fetcher =
        new SafeFetcher(new FetchPolicy(Set.of("127.0.0.1"), 65536, Duration.ofSeconds(2)));
    try (JwksCache empty =
        new JwksCache(
            () -> fetcher.fetch(jwks, true),
            FetchPolicy.describe(jwks),
            "gateway",
            Clock.systemUTC(),
            JwksCache.Settings.withMaxAge(Duration.ofHours(1)))) {
      Javalin server =
          start(
              settings(4),
              CatalogueServer.IDLE_TIMEOUT,
              Authenticator.gateway(new TokenVerifier(settings, empty::find), Clock.systemUTC()));
      try {
        HttpResponse<byte[]> response =
            post(
                server,
                query("schema", ID),
                new byte[1],
                "Authorization",
                "Bearer " + token("p", true),
                "Content-Type",
                "application/json");
        assertProblem(response, 503, "GATEWAY_JWKS_UNAVAILABLE");
        assertThat(response.headers().firstValue("Retry-After")).hasValue("10");
      } finally {
        server.stop();
      }
    } finally {
      gateway.serve(gateway.jwks(TestGateway.EC_KID, TestGateway.RSA_KID));
    }
  }

  // --- AC-7, AC-8, EC-5: ownership and conflicts ---

  @Test
  void refusesAnotherPublishersIdAndAnIdWithoutOwner() throws Exception {
    assertThat(upload("publisher-1", "schema", ID, new byte[] {1}, "application/json").statusCode())
        .isEqualTo(201);

    assertProblem(
        upload("publisher-2", "schema", ID, new byte[] {2}, "application/json"),
        403,
        "ID_OWNED_BY_ANOTHER_PUBLISHER");
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          "INSERT INTO held_id (id, artifact_type, owner_sub, created_at)"
              + " VALUES ('urn:legacy', 'schema', NULL, now())");
    }
    assertProblem(
        upload("publisher-1", "schema", "urn:legacy", new byte[] {3}, "application/json"),
        403,
        "ID_WITHOUT_OWNER");
    assertThat(artifactRows()).isEqualTo(1);
    assertThat(logLines())
        .contains(
            "artifact.upload_rejected code=ID_OWNED_BY_ANOTHER_PUBLISHER"
                + " publisher=\"publisher-2\"");
  }

  @Test
  void refusesConflictsWith409() throws Exception {
    byte[] body = "{\"c\":1}".getBytes(StandardCharsets.UTF_8);
    assertThat(upload("p", "schema", ID, body, "application/json; charset=utf-8").statusCode())
        .isEqualTo(201);

    assertProblem(
        upload("p", "codelist", ID, new byte[] {9}, "application/json"),
        409,
        "CONFLICTING_ID_TYPE");
    assertProblem(
        upload("p", "schema", ID + "/2", body, "application/json"), 409, "CONFLICTING_DIGEST");
    assertProblem(
        upload("p", "codelist", "urn:c", body, "application/json; charset=utf-8"),
        409,
        "CONFLICTING_DIGEST");
    assertThat(artifactRows()).isEqualTo(1);
    assertNoTemporaryFiles();
  }

  // --- AC-9: size limits ---

  @Test
  void acceptsExactlyTheLimitAndRefusesOneByteMore() throws Exception {
    byte[] exact = new byte[(int) CONFIG_LIMIT];
    byte[] over = new byte[(int) CONFIG_LIMIT + 1];
    over[0] = 1;

    assertThat(upload("p", "configuration", ID, exact, "text/plain").statusCode()).isEqualTo(201);
    HttpResponse<byte[]> tooLarge = upload("p", "configuration", ID + "2", over, "text/plain");
    assertProblem(tooLarge, 413, "UPLOAD_TOO_LARGE");
    assertThat(artifactRows()).isEqualTo(1);
  }

  @Test
  void refusesAnOversizedChunkedBodyAsSoonAsItPassesTheLimit() throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + app.port() + query("configuration", ID)))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", "Bearer " + token("p", true))
            .header("Content-Type", "text/plain")
            .POST(
                HttpRequest.BodyPublishers.ofInputStream(
                    () -> new java.io.ByteArrayInputStream(new byte[(int) CONFIG_LIMIT + 10])))
            .build();
    HttpResponse<byte[]> response =
        validated("POST", query("configuration", ID), CLIENT.send(request, ofBytes()));

    assertProblem(response, 413, "UPLOAD_TOO_LARGE");
    assertThat(artifactRows()).isZero();
    assertNoTemporaryFiles();
  }

  @Test
  void refusesAnAnnouncedOversizeBeforeTheBodyIsSent() throws Exception {
    try (Socket socket =
        rawUpload(
            app,
            query("configuration", ID),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Content-Length: " + (CONFIG_LIMIT + 1),
            "Expect: 100-continue")) {
      String head = readHead(socket.getInputStream());
      assertThat(head).startsWith("HTTP/1.1 413 ");
    }
  }

  // --- EC-2: Expect: 100-continue ---

  @Test
  void sends100ContinueOnlyForAcceptedUploads() throws Exception {
    try (Socket socket =
        rawUpload(
            app,
            query("evidence", null),
            "Authorization: Bearer " + token("reader", false),
            "Content-Type: text/plain",
            "Content-Length: 3",
            "Expect: 100-continue")) {
      assertThat(readHead(socket.getInputStream())).startsWith("HTTP/1.1 403 ");
    }
    try (Socket socket =
        rawUpload(
            app,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/html",
            "Content-Length: 3",
            "Expect: 100-continue")) {
      assertThat(readHead(socket.getInputStream())).startsWith("HTTP/1.1 415 ");
    }
    try (Socket socket =
        rawUpload(
            app,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Content-Length: 3",
            "Expect: 100-continue")) {
      InputStream in = socket.getInputStream();
      assertThat(readHead(in)).startsWith("HTTP/1.1 100 ");
      socket.getOutputStream().write("abc".getBytes(StandardCharsets.US_ASCII));
      assertThat(readHead(in)).startsWith("HTTP/1.1 201 ");
    }
  }

  // --- AC-10 to AC-12, EC-7: media types and encodings ---

  @Test
  void refusesMediaTypesOffTheList() throws Exception {
    byte[] body = {1};
    assertProblem(
        upload("p", "schema-bundle", ID, body, "text/csv"), 415, "UNSUPPORTED_MEDIA_TYPE");
    assertProblem(
        upload("p", "evidence", null, body, "multipart/form-data; boundary=x"),
        415,
        "UNSUPPORTED_MEDIA_TYPE");
    assertProblem(
        upload("p", "evidence", null, body, "not a media type"), 415, "UNSUPPORTED_MEDIA_TYPE");
    assertProblem(
        post(app, query("evidence", null), body, "Authorization", "Bearer " + token("p", true)),
        415,
        "UNSUPPORTED_MEDIA_TYPE");
    for (String active :
        List.of(
            "text/html",
            "application/xhtml+xml",
            "IMAGE/SVG+XML; charset=utf-8",
            "text/javascript",
            "application/javascript",
            "application/ecmascript")) {
      assertProblem(
          upload("p", "evidence", null, body, active), 415, "ACTIVE_CONTENT_NOT_ACCEPTED");
    }
    assertProblem(
        upload("p", "evidence", null, body, "text/plain", "Content-Encoding", "gzip"),
        415,
        "UNSUPPORTED_CONTENT_ENCODING");
    assertThat(
            upload("p", "evidence", null, body, "Text/Plain", "Content-Encoding", "identity")
                .statusCode())
        .isEqualTo(201);
    assertThat(artifactRows()).isEqualTo(1);
  }

  @Test
  void activeContentIsRefusedEvenWhenAConfiguredListContainsIt() throws Exception {
    UploadSettings defaults = UploadSettings.defaults();
    Map<ArtifactType, Set<String>> lists = new EnumMap<>(defaults.mediaTypes());
    lists.put(ArtifactType.EVIDENCE, Set.of("text/html", "text/plain"));
    UploadSettings unsafe = new UploadSettings(defaults.maxBytes(), lists, 4);
    assertThat(unsafe.allows(ArtifactType.EVIDENCE, "text/html")).isFalse();
    assertThat(unsafe.allows(ArtifactType.EVIDENCE, "text/plain")).isTrue();
  }

  @Test
  void aSchemaBundleWithHtmlInsideIsStoredAsOpaqueBytes() throws Exception {
    byte[] zip = "PK\u0003\u0004<html><script>x</script></html>".getBytes(StandardCharsets.UTF_8);
    HttpResponse<byte[]> response = upload("p", "schema-bundle", ID, zip, "application/zip");
    assertThat(response.statusCode()).isEqualTo(201);
    HttpResponse<byte[]> bytes = get(json(response).path("href").asString());
    assertThat(bytes.body()).isEqualTo(zip);
    assertThat(bytes.headers().firstValue("Content-Security-Policy"))
        .hasValue("sandbox; default-src 'none'");
  }

  // --- AC-13: concurrency ---

  @Test
  void refusesUploadsBeyondTheConcurrencyLimitUntilOneFinishes() throws Exception {
    Javalin limited = start(settings(1), CatalogueServer.IDLE_TIMEOUT, authenticator);
    try (Socket slow =
        rawUpload(
            limited,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Content-Length: 4")) {
      OutputStream out = slow.getOutputStream();
      out.write('a');
      out.flush();
      // The first upload holds the only slot while it waits for the rest of its body
      awaitUploadInProgress();
      HttpResponse<byte[]> refused =
          post(
              limited,
              query("evidence", null),
              new byte[] {1},
              "Authorization",
              "Bearer " + token("p", true),
              "Content-Type",
              "text/plain");
      assertProblem(refused, 503, "TOO_MANY_UPLOADS");
      assertThat(refused.headers().firstValue("Retry-After")).hasValue("10");

      out.write("bcd".getBytes(StandardCharsets.US_ASCII));
      out.flush();
      assertThat(readHead(slow.getInputStream())).startsWith("HTTP/1.1 201 ");
      HttpResponse<byte[]> next =
          post(
              limited,
              query("evidence", null),
              new byte[] {2},
              "Authorization",
              "Bearer " + token("p", true),
              "Content-Type",
              "text/plain");
      assertThat(next.statusCode()).isEqualTo(201);
    } finally {
      limited.stop();
    }
  }

  private void awaitUploadInProgress() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      if (Files.isDirectory(temp)) {
        try (Stream<Path> files = Files.list(temp)) {
          if (files.findAny().isPresent()) {
            return;
          }
        }
      }
      Thread.sleep(20);
    }
    throw new AssertionError("upload did not start");
  }

  // --- AC-15, AC-17: broken uploads ---

  @Test
  void abortsAStalledUpload() throws Exception {
    Javalin quick = start(settings(4), Duration.ofSeconds(1), authenticator);
    try (Socket socket =
        rawUpload(
            quick,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Content-Length: 100")) {
      socket.getOutputStream().write("partial".getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();
      awaitLog("artifact.upload_aborted");
    } finally {
      quick.stop();
    }
    assertAborted();
  }

  @Test
  void abortsAnUploadShorterThanItsContentLength() throws Exception {
    try (Socket socket =
        rawUpload(
            app,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Content-Length: 100")) {
      socket.getOutputStream().write("short".getBytes(StandardCharsets.US_ASCII));
      socket.shutdownOutput();
      awaitLog("artifact.upload_aborted");
    }
    assertAborted();
  }

  @Test
  void abortsAnUploadWhoseClientDisconnects() throws Exception {
    Socket socket =
        rawUpload(
            app,
            query("evidence", null),
            "Authorization: Bearer " + token("p", true),
            "Content-Type: text/plain",
            "Transfer-Encoding: chunked");
    socket.getOutputStream().write("5\r\nhello\r\n".getBytes(StandardCharsets.US_ASCII));
    socket.getOutputStream().flush();
    awaitUploadInProgress();
    socket.setSoLinger(true, 0);
    socket.close();
    awaitLog("artifact.upload_aborted");
    assertAborted();
  }

  private void awaitLog(String event) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      if (logLines().stream().anyMatch(l -> l.startsWith(event))) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError(event + " not logged: " + logLines());
  }

  private void assertAborted() throws Exception {
    assertThat(artifactRows()).isZero();
    assertThat(blobFiles()).isZero();
    assertNoTemporaryFiles();
    assertThat(
            logs.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("artifact.upload_aborted"))
                .map(ILoggingEvent::getLevel))
        .containsOnly(Level.INFO);
  }

  // --- AC-16, EC-10: failures ---

  @Test
  void anUnavailableBlobStoreIs503AndNothingBecomesVisible() throws Exception {
    blobStore.unavailable = true;
    byte[] body = "{\"b\":1}".getBytes(StandardCharsets.UTF_8);

    HttpResponse<byte[]> response = upload("p", "schema", ID, body, "application/json");

    assertProblem(response, 503, "BLOB_STORE_UNAVAILABLE");
    assertThat(response.headers().firstValue("Retry-After")).hasValue("10");
    assertThat(artifactRows()).isZero();
    assertThat(get("/v1/artifacts/sha256/" + sha256(body)).statusCode()).isEqualTo(404);
    assertThat(json(get("/v1/artifacts?id=" + ID)).path("items").size()).isZero();
    assertNoTemporaryFiles();

    blobStore.configurationProblem = true;
    assertProblem(
        upload("p", "schema", ID, body, "application/json"), 503, "BLOB_STORE_UNAVAILABLE");
    assertThat(logLines(Level.ERROR)).anyMatch(l -> l.startsWith("blob_store.unavailable"));
  }

  @Test
  void anUnusableTemporaryDirectoryIs503() throws Exception {
    Files.writeString(temp, "not a directory");
    try {
      HttpResponse<byte[]> response = upload("p", "evidence", null, new byte[] {1}, "text/plain");
      assertProblem(response, 503, "TEMPORARY_STORAGE_UNAVAILABLE");
      assertThat(response.headers().firstValue("Retry-After")).hasValue("10");
      assertThat(logLines(Level.ERROR))
          .anyMatch(l -> l.startsWith("upload.temporary_storage_failed"));
      assertThat(artifactRows()).isZero();
    } finally {
      Files.delete(temp);
    }
  }

  // --- EC-3, EC-4: parallel uploads ---

  @Test
  void parallelUploadsOfTheSameBytesUnderTheSameIdBothSucceed() throws Exception {
    byte[] body = "{\"p\":1}".getBytes(StandardCharsets.UTF_8);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<HttpResponse<byte[]>> a =
          CompletableFuture.supplyAsync(() -> uploadUnchecked("p", body), pool);
      CompletableFuture<HttpResponse<byte[]>> b =
          CompletableFuture.supplyAsync(() -> uploadUnchecked("p", body), pool);
      assertThat(List.of(a.get().statusCode(), b.get().statusCode()))
          .containsAnyOf(201)
          .allMatch(s -> s == 200 || s == 201);
    } finally {
      pool.shutdown();
    }
    assertThat(blobFiles()).isEqualTo(1);
  }

  @Test
  void parallelFirstUploadsOfTwoPublishersGiveOneOwner() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<HttpResponse<byte[]>> a =
          CompletableFuture.supplyAsync(() -> uploadUnchecked("p-a", new byte[] {1}), pool);
      CompletableFuture<HttpResponse<byte[]>> b =
          CompletableFuture.supplyAsync(() -> uploadUnchecked("p-b", new byte[] {2}), pool);
      assertThat(List.of(a.get().statusCode(), b.get().statusCode()))
          .containsExactlyInAnyOrder(201, 403);
    } finally {
      pool.shutdown();
    }
  }

  private HttpResponse<byte[]> uploadUnchecked(String sub, byte[] body) {
    try {
      return upload(sub, "schema", ID, body, "application/json");
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  // --- AC-21: logs ---

  @Test
  void logsNeitherBytesNorTokensNorTheQueryString() throws Exception {
    String secretId = "https://example.org/secret-id-" + System.nanoTime();
    String token = token("p", true);
    byte[] body = "BODY-MARKER-123".getBytes(StandardCharsets.UTF_8);
    post(
        app,
        query("method", secretId),
        body,
        "Authorization",
        "Bearer " + token,
        "Content-Type",
        "text/plain");
    post(
        app,
        query("method", secretId + "x"),
        body,
        "Authorization",
        "Bearer " + token,
        "Content-Type",
        "text/html");
    String all = String.join("\n", logLines());
    assertThat(all)
        .contains("artifact.uploaded")
        .contains("artifact.upload_rejected code=ACTIVE_CONTENT_NOT_ACCEPTED")
        .doesNotContain("secret-id")
        .doesNotContain("BODY-MARKER")
        .doesNotContain(token)
        .doesNotContain("artifactType=method&");
  }
}
