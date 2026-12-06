package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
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
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** POST /v1/definitions and /v1/profiles in the process, against embedded PostgreSQL. */
class PublicationRoutesTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());

  private static final String UNIT = "http://qudt.org/vocab/unit/PERCENT";
  private static final String ACCURACY = "https://example.org/definitions/accuracy";
  private static final String SMOKE = "https://example.org/definitions/smoke";
  private static final String PROFILE = "https://example.org/profiles/triage";
  private static final String PURPOSE = "https://example.org/purposes/triage";
  private static final String DEFINITIONS = "/v1/definitions";
  private static final String PROFILES = "/v1/profiles";

  private static EmbeddedPostgres postgres;
  private static int databases;
  private static TestGateway gateway;
  private static int jwksPort;

  @TempDir Path blobs;
  @TempDir Path work;

  private HikariDataSource pool;
  private ArtifactStore store;
  private JwksCache cache;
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
    String name = "publication_" + ++databases;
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
    store =
        new ArtifactStore(
            pool,
            new FileBlobStore(blobs),
            Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC),
            work);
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
    app = start(Authenticator.gateway(new TokenVerifier(settings, cache::find), Clock.systemUTC()));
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

  private Javalin start(Authenticator auth) {
    ArtifactRoutes artifacts = new ArtifactRoutes(store, PublicUrls.relative());
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, PublicUrls.relative(), auth, UploadSettings.defaults());
    PublicationRoutes publications =
        new PublicationRoutes(
            new DocumentPublication(store), store, artifacts, PublicUrls.relative(), auth);
    return CatalogueServer.create(
            "127.0.0.1",
            0,
            TestHealth.alwaysReady(),
            OpenApiDocument.load(),
            routes -> {
              artifacts.register(routes);
              uploads.register(routes);
              publications.register(routes);
            })
        .start();
  }

  // --- documents ---

  private static String measurement(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"measurement\",\"name\":\"Accuracy\",\"assessedProperty\":\"accuracy\","
        + "\"parameterSchema\":{\"type\":\"object\",\"properties\":{\"dataset\":"
        + "{\"type\":\"string\"}},\"required\":[\"dataset\"],\"additionalProperties\":false},"
        + "\"interpretation\":\"Share of correct answers.\",\"indeterminateCases\":[],"
        + "\"valueType\":\"decimal\",\"unit\":\""
        + UNIT
        + "\"}";
  }

  private static String smokeTest(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"test\",\"name\":\"Smoke test\",\"assessedProperty\":\"starts\","
        + "\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Passes if the system starts.\",\"indeterminateCases\":[]}";
  }

  private static String pin(String id, String document) throws Exception {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + sha256(bytes(document))
        + "\"}}";
  }

  private static String accuracyRequirement(String id, String pin, String parameters) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Accuracy.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":"
        + parameters
        + "},\"condition\":{\"operator\":\"gte\",\"expected\":{\"type\":\"decimal\","
        + "\"value\":\"90\",\"unit\":\""
        + UNIT
        + "\"}}}";
  }

  private static String smokeRequirement(String id, String pin) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Starts.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":{}},\"condition\":{\"operator\":\"eq\",\"expected\":"
        + "{\"type\":\"boolean\",\"value\":true}}}";
  }

  private static String profile(String id, String version, String requirements) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"name\":\"Triage\",\"purpose\":{\"id\":\""
        + PURPOSE
        + "\",\"description\":\"Triage.\"},\"requirements\":["
        + requirements
        + "]}";
  }

  /** Publishes both definitions and returns a profile that pins them. */
  private String profileWithDefinitions(String version) throws Exception {
    String accuracy = measurement(ACCURACY, "1.0");
    String smoke = smokeTest(SMOKE, "1.0");
    assertThat(publish(DEFINITIONS, accuracy).statusCode()).isEqualTo(201);
    assertThat(publish(DEFINITIONS, smoke).statusCode()).isEqualTo(201);
    return profile(
        PROFILE,
        version,
        accuracyRequirement("accuracy", pin(ACCURACY, accuracy), "{\"dataset\":\"cases\"}")
            + ","
            + smokeRequirement("smoke", pin(SMOKE, smoke)));
  }

  // --- helpers ---

  private static byte[] bytes(String document) {
    return document.getBytes(StandardCharsets.UTF_8);
  }

  private static String token(String sub, boolean publisher) {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, sub);
    if (publisher) {
      claims.put("roles", List.of("ofc:publish"));
    }
    claims.put("name", "Lab " + sub);
    return gateway.es256(claims);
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

  private HttpResponse<byte[]> publish(
      String sub, String path, byte[] body, String contentType, String... more)
      throws IOException, InterruptedException {
    List<String> headers = new ArrayList<>();
    headers.add("Authorization");
    headers.add("Bearer " + token(sub, true));
    headers.add("Content-Type");
    headers.add(contentType);
    headers.addAll(List.of(more));
    return post(app, path, body, headers.toArray(String[]::new));
  }

  private HttpResponse<byte[]> publish(String path, String document)
      throws IOException, InterruptedException {
    return publish("publisher-1", path, bytes(document), "application/json");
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

  private HttpResponse<byte[]> get(String path) throws IOException, InterruptedException {
    return validated(
        "GET",
        path,
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
                .timeout(Duration.ofSeconds(10))
                .build(),
            ofBytes()));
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

  private static List<String> violationCodes(HttpResponse<byte[]> response) {
    return json(response)
        .path("violations")
        .valueStream()
        .map(v -> v.path("code").asString())
        .toList();
  }

  private static List<String> violationPointers(HttpResponse<byte[]> response) {
    return json(response)
        .path("violations")
        .valueStream()
        .map(v -> v.path("pointer").asString())
        .toList();
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private long artifactRows() throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        var rs = s.executeQuery("SELECT count(*) FROM artifact")) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private List<String> logLines() {
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  private Socket raw(String path, String... headerLines) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), app.port());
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

  // --- AC-1, AC-3, AC-7, AC-14, AC-15: publish, re-publish, read ---

  @Test
  void publishesDefinitionsAndAProfileAndServesThemExactly() throws Exception {
    String document = profileWithDefinitions("1");

    HttpResponse<byte[]> created = publish(PROFILES, document);

    assertThat(created.statusCode()).isEqualTo(201);
    String hex = sha256(bytes(document));
    assertThat(created.headers().firstValue("Location")).hasValue("/v1/artifacts/sha256/" + hex);
    assertThat(created.headers().firstValue("Cache-Control")).hasValue("no-store");
    JsonNode body = json(created);
    assertThat(body.path("artifactType").asString()).isEqualTo("profile");
    assertThat(body.path("mediaType").asString()).isEqualTo("application/json");
    assertThat(body.path("ids").get(0).asString()).isEqualTo(PROFILE);
    assertThat(body.path("publisherLabel").asString()).isEqualTo("Lab publisher-1");
    assertThat(body.path("profile").path("id").asString()).isEqualTo(PROFILE);
    assertThat(body.path("profile").path("version").asString()).isEqualTo("1");
    assertThat(body.path("profile").path("name").asString()).isEqualTo("Triage");
    assertThat(body.path("profile").path("purpose").path("id").asString()).isEqualTo(PURPOSE);
    assertThat(body.has("definition")).isFalse();

    HttpResponse<byte[]> metadata = get("/v1/artifacts/sha256/" + hex);
    assertThat(metadata.body()).isEqualTo(created.body());
    HttpResponse<byte[]> download =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + app.port() + "/artifacts/sha256/" + hex))
                .build(),
            ofBytes());
    assertThat(download.body()).isEqualTo(bytes(document));

    JsonNode definition =
        json(get("/v1/artifacts/sha256/" + sha256(bytes(measurement(ACCURACY, "1.0")))));
    assertThat(definition.path("definition").path("kind").asString()).isEqualTo("measurement");
    assertThat(definition.path("definition").path("name").asString()).isEqualTo("Accuracy");
    assertThat(definition.path("definition").path("version").asString()).isEqualTo("1.0");
    assertThat(definition.has("profile")).isFalse();
  }

  @Test
  void anIdenticalRePublishIs200WithTheSameAnswer() throws Exception {
    String document = smokeTest(SMOKE, "1.0");
    HttpResponse<byte[]> first = publish(DEFINITIONS, document);
    long rows = artifactRows();

    HttpResponse<byte[]> again = publish(DEFINITIONS, document);
    HttpResponse<byte[]> charset =
        publish("publisher-1", DEFINITIONS, bytes(document), "Application/JSON; Charset=\"UTF-8\"");

    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(again.body()).isEqualTo(first.body());
    assertThat(again.headers().firstValue("Location"))
        .isEqualTo(first.headers().firstValue("Location"));
    assertThat(charset.statusCode()).isEqualTo(200);
    assertThat(json(charset).path("mediaType").asString()).isEqualTo("application/json");
    assertThat(artifactRows()).isEqualTo(rows);
    assertThat(logLines())
        .anyMatch(l -> l.startsWith("definition.published") && l.contains("outcome=stored"))
        .anyMatch(l -> l.startsWith("definition.published") && l.contains("outcome=unchanged"));
  }

  @Test
  void theVersionsListCarriesTheVersionOnlyForDocuments() throws Exception {
    publish(DEFINITIONS, smokeTest(SMOKE, "1.0"));
    publish(DEFINITIONS, smokeTest(SMOKE, "2.0"));
    store.store(
        new Publisher("publisher-1", null),
        new StoreRequest("schema", "application/json", "https://example.org/schemas/s", null),
        new ByteArrayInputStream(bytes("{}")));

    JsonNode items =
        json(get("/v1/artifacts?id=" + URLEncoder.encode(SMOKE, StandardCharsets.UTF_8)))
            .path("items");
    assertThat(items.valueStream().map(i -> i.path("version").asString()).toList())
        .containsExactlyInAnyOrder("1.0", "2.0");

    JsonNode schema =
        json(get("/v1/artifacts?id=https%3A%2F%2Fexample.org%2Fschemas%2Fs")).path("items").get(0);
    assertThat(schema.has("version")).isFalse();
    JsonNode schemaMetadata = json(get("/v1/artifacts/sha256/" + sha256(bytes("{}"))));
    assertThat(schemaMetadata.has("definition")).isFalse();
    assertThat(schemaMetadata.has("profile")).isFalse();
  }

  // --- AC-2, AC-4, AC-5, AC-6, EC-1, EC-4, EC-7: refusals with violations ---

  @Test
  void passesOffCoresViolationsThroughUnchanged() throws Exception {
    String external =
        measurement(ACCURACY, "1")
            .replace(
                "\"parameterSchema\":{",
                "\"parameterSchema\":{\"$ref\":\"https://example.org/other.json\",");

    HttpResponse<byte[]> missing =
        publish(DEFINITIONS, measurement(ACCURACY, "1").replace("\"name\":\"Accuracy\",", ""));
    HttpResponse<byte[]> reference = publish(DEFINITIONS, external);
    HttpResponse<byte[]> wrongType = publish(PROFILES, smokeTest(SMOKE, "1"));
    HttpResponse<byte[]> duplicate =
        publish(DEFINITIONS, "{\"id\":1," + smokeTest(SMOKE, "1").substring(1));

    assertProblem(missing, 422, "INVALID_DEFINITION");
    JsonNode violation = json(missing).path("violations").get(0);
    assertThat(violation.path("code").asString()).isEqualTo("MISSING_MEMBER");
    assertThat(violation.path("pointer").asString()).isEmpty();
    assertThat(violation.path("message").asString()).contains("name");
    assertProblem(reference, 422, "INVALID_DEFINITION");
    assertThat(violationCodes(reference)).contains("UNRESOLVABLE_SCHEMA_REFERENCE");
    assertThat(violationPointers(reference)).allMatch(p -> p.startsWith("/parameterSchema"));
    assertProblem(wrongType, 422, "INVALID_PROFILE");
    assertThat(violationCodes(wrongType)).contains("INVALID_ENUM_VALUE");
    assertProblem(duplicate, 422, "INVALID_DEFINITION");
    assertThat(violationCodes(duplicate)).contains("DUPLICATE_MEMBER");
    assertThat(artifactRows()).isZero();
    assertThat(logLines())
        .contains(
            "publication.rejected endpoint=definition code=INVALID_DEFINITION"
                + " violations=MISSING_MEMBER publisher=\"publisher-1\"");
  }

  @Test
  void refusesUnresolvedPinsAndRequirementsThatDoNotFit() throws Exception {
    String accuracy = measurement(ACCURACY, "1.0");
    publish(DEFINITIONS, accuracy);
    long rows = artifactRows();

    HttpResponse<byte[]> unresolved =
        publish(
            PROFILES,
            profile(
                PROFILE,
                "1",
                accuracyRequirement("a", pin(ACCURACY, accuracy), "{\"dataset\":\"x\"}")
                    + ","
                    + smokeRequirement("b", pin(SMOKE, smokeTest(SMOKE, "1.0")))));
    HttpResponse<byte[]> schema =
        publish(
            PROFILES,
            profile(PROFILE, "1", accuracyRequirement("a", pin(ACCURACY, accuracy), "{}")));

    assertProblem(unresolved, 422, "UNRESOLVED_DEFINITION");
    assertThat(violationPointers(unresolved))
        .containsExactly("/requirements/1/statement/definition");
    assertThat(violationCodes(unresolved)).containsExactly("UNRESOLVED_DEFINITION");
    assertProblem(schema, 422, "INVALID_PROFILE");
    assertThat(violationCodes(schema)).containsExactly("SCHEMA_VIOLATION");
    assertThat(violationPointers(schema)).allMatch(p -> p.startsWith("/requirements/0/"));
    assertThat(artifactRows()).isEqualTo(rows);
  }

  // --- AC-8 to AC-11, EC-8: versions and ownership ---

  @Test
  void versionsAreImmutableAndBelongToTheOwner() throws Exception {
    String document = smokeTest(SMOKE, "1.0");
    publish(DEFINITIONS, document);

    assertProblem(publish(DEFINITIONS, document + " "), 409, "VERSION_TAKEN");
    assertThat(publish(DEFINITIONS, smokeTest(SMOKE, "1.1")).statusCode()).isEqualTo(201);
    assertProblem(
        publish("publisher-2", DEFINITIONS, bytes(document), "application/json"),
        403,
        "ID_OWNED_BY_ANOTHER_PUBLISHER");
    assertProblem(
        publish("publisher-2", DEFINITIONS, bytes(smokeTest(SMOKE, "3")), "application/json"),
        403,
        "ID_OWNED_BY_ANOTHER_PUBLISHER");
    assertProblem(
        publish(PROFILES, profile(SMOKE, "1", smokeRequirement("s", pin(SMOKE, document)))),
        409,
        "CONFLICTING_ID_TYPE");
    assertThat(logLines())
        .contains(
            "publication.rejected endpoint=definition code=VERSION_TAKEN"
                + " publisher=\"publisher-1\"");
  }

  @Test
  void refusesTooLongVersionsAndIds() throws Exception {
    HttpResponse<byte[]> version = publish(DEFINITIONS, smokeTest(SMOKE, "v".repeat(256)));
    HttpResponse<byte[]> id =
        publish(DEFINITIONS, smokeTest("https://example.org/" + "a".repeat(2029), "1"));

    assertProblem(version, 422, "VERSION_TOO_LONG");
    assertThat(violationPointers(version)).containsExactly("/version");
    assertProblem(id, 422, "ID_NOT_ACCEPTED");
    assertThat(violationPointers(id)).containsExactly("/id");
    assertThat(artifactRows()).isZero();
  }

  @Test
  void bytesHeldAsAnotherTypeAreAConflict() throws Exception {
    String document = smokeTest(SMOKE, "1");
    store.store(
        new Publisher("publisher-1", null),
        new StoreRequest("schema", "application/json", "https://example.org/schemas/s", null),
        new ByteArrayInputStream(bytes(document)));

    assertProblem(publish(DEFINITIONS, document), 409, "CONFLICTING_DIGEST");
  }

  // --- AC-12: request rules ---

  @ParameterizedTest
  @ValueSource(
      strings = {
        "text/json",
        "application/ld+json",
        "application/json; charset=iso-8859-1",
        "application/json; profile=x",
        "application/json;",
        "application/json; charset"
      })
  void refusesOtherContentTypes(String contentType) throws Exception {
    assertProblem(
        publish("p", DEFINITIONS, bytes(smokeTest(SMOKE, "1")), contentType),
        415,
        "UNSUPPORTED_MEDIA_TYPE");
    assertThat(artifactRows()).isZero();
  }

  @Test
  void refusesCompressionAndAMissingContentType() throws Exception {
    byte[] body = bytes(smokeTest(SMOKE, "1"));
    assertProblem(
        publish("p", DEFINITIONS, body, "application/json", "Content-Encoding", "gzip"),
        415,
        "UNSUPPORTED_CONTENT_ENCODING");
    assertProblem(
        post(app, PROFILES, body, "Authorization", "Bearer " + token("p", true)),
        415,
        "UNSUPPORTED_MEDIA_TYPE");
    assertThat(
            publish("p", DEFINITIONS, body, "application/json", "Content-Encoding", "identity")
                .statusCode())
        .isEqualTo(201);
  }

  @Test
  void checksTheContentDigest() throws Exception {
    byte[] body = bytes(smokeTest(SMOKE, "1"));
    String good =
        "sha-256=:"
            + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body))
            + ":";

    assertProblem(
        publish("p", DEFINITIONS, body, "application/json", "Content-Digest", "sha-256=abc"),
        400,
        "INVALID_CONTENT_DIGEST");
    assertProblem(
        publish(
            "p",
            DEFINITIONS,
            body,
            "application/json",
            "Content-Digest",
            "sha-256=:" + Base64.getEncoder().encodeToString(new byte[32]) + ":"),
        422,
        "DIGEST_MISMATCH");
    assertThat(artifactRows()).isZero();
    assertThat(
            publish("p", DEFINITIONS, body, "application/json", "Content-Digest", good)
                .statusCode())
        .isEqualTo(201);
  }

  @Test
  void refusesAnAnnouncedOversizeBeforeTheBodyIsSent() throws Exception {
    try (Socket socket =
        raw(
            PROFILES,
            "Authorization: Bearer " + token("p", true),
            "Content-Type: application/json",
            "Content-Length: " + (ArtifactStore.MAX_DATABASE_SIZE + 1),
            "Expect: 100-continue")) {
      assertThat(readHead(socket.getInputStream())).startsWith("HTTP/1.1 413 ");
    }
  }

  @Test
  void refusesAChunkedBodyAsSoonAsItPasses1MiB() throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + DEFINITIONS))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", "Bearer " + token("p", true))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofInputStream(
                    () -> new ByteArrayInputStream(new byte[ArtifactStore.MAX_DATABASE_SIZE + 1])))
            .build();
    HttpResponse<byte[]> response = validated("POST", DEFINITIONS, CLIENT.send(request, ofBytes()));

    assertProblem(response, 413, "UPLOAD_TOO_LARGE");
    assertThat(artifactRows()).isZero();
  }

  @Test
  void aBodyShorterThanItsContentLengthIsAborted() throws Exception {
    try (Socket socket =
        raw(
            DEFINITIONS,
            "Authorization: Bearer " + token("p", true),
            "Content-Type: application/json",
            "Content-Length: 100")) {
      socket.getOutputStream().write("{}".getBytes(StandardCharsets.US_ASCII));
      socket.shutdownOutput();
      awaitLog("publication.aborted");
    }
    assertThat(artifactRows()).isZero();
  }

  // --- AC-13: gateway and role ---

  @Test
  void refusesCallersWithoutValidTokenOrRole() throws Exception {
    byte[] body = bytes(smokeTest(SMOKE, "1"));
    assertProblem(
        post(app, DEFINITIONS, body, "Content-Type", "application/json"),
        401,
        "AUTHENTICATION_FAILED");
    assertProblem(
        post(
            app,
            PROFILES,
            body,
            "Authorization",
            "Bearer " + token("reader", false),
            "Content-Type",
            "application/json"),
        403,
        "PUBLISHER_ROLE_REQUIRED");
    assertThat(artifactRows()).isZero();
    assertThat(logLines())
        .contains("publication.rejected endpoint=definition code=AUTHENTICATION_FAILED")
        .contains(
            "publication.rejected endpoint=profile code=PUBLISHER_ROLE_REQUIRED"
                + " publisher=\"reader\"");

    Javalin off = start(Authenticator.notConfigured());
    try {
      HttpResponse<byte[]> response =
          post(off, DEFINITIONS, body, "Content-Type", "application/json");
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
          start(Authenticator.gateway(new TokenVerifier(settings, empty::find), Clock.systemUTC()));
      try {
        HttpResponse<byte[]> response =
            post(
                server,
                PROFILES,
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

  // --- AC-19: logs ---

  @Test
  void logsNeitherDocumentsNorTokensNorIds() throws Exception {
    String document = profileWithDefinitions("1");
    publish(PROFILES, document);
    publish(PROFILES, document.replace("\"version\":\"1\"", "\"version\":\"1\" "));
    publish(PROFILES, profile(PROFILE, "2", smokeRequirement("s", pin(SMOKE, "unknown"))));

    String token = token("publisher-1", true);
    assertThat(logLines())
        .anyMatch(l -> l.startsWith("profile.published") && l.contains("outcome=stored"))
        .anyMatch(l ->
            l.equals(
                "publication.rejected endpoint=profile code=UNRESOLVED_DEFINITION"
                    + " violations=UNRESOLVED_DEFINITION publisher=\"publisher-1\""))
        .noneMatch(l -> l.contains(PROFILE) || l.contains(SMOKE) || l.contains(ACCURACY))
        .noneMatch(l -> l.contains("Triage") || l.contains("requirements"))
        .noneMatch(l -> l.contains(token.substring(0, 20)));
  }

  @Test
  void contentTypeRuleAcceptsOnlyCharsetUtf8() {
    assertThat(PublicationRoutes.isJson("application/json")).isTrue();
    assertThat(PublicationRoutes.isJson(" APPLICATION/JSON ;charset=utf-8")).isTrue();
    assertThat(PublicationRoutes.isJson("application/json; charset=\"utf-8\"")).isTrue();
    assertThat(PublicationRoutes.isJson("application/json; charset=\"utf-8")).isFalse();
    assertThat(PublicationRoutes.isJson("application/json; x=utf-8")).isFalse();
    assertThat(PublicationRoutes.isJson("application/jsonx")).isFalse();
  }
}
