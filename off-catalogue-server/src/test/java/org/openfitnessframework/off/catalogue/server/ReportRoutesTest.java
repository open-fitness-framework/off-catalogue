package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** POST /v1/reports in the process (PROJ-7), against embedded PostgreSQL and a fake issuer. */
class ReportRoutesTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";
  private static final String ISSUER = "https://issuer.test/jwks";
  private static final String ID = "https://issuer.test/reports/1";
  private static final String VC = "application/vc+jwt";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());

  private static EmbeddedPostgres postgres;
  private static int databases;
  private static TestGateway gateway;
  private static int jwksPort;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private JwksCache cache;
  private Javalin app;
  private ListAppender<ILoggingEvent> logs;
  private final Map<String, Object> answers = new ConcurrentHashMap<>();
  private final AtomicInteger fetches = new AtomicInteger();
  private final TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");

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
    String name = "reports_" + ++databases;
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
    Clock clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
    store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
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
    answers.put(ISSUER, TestReports.jwksOf(key));
    app = start(Authenticator.gateway(new TokenVerifier(settings, cache::find), Clock.systemUTC()));
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ReportRoutes.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(ReportRoutes.class)).detachAppender(logs);
    app.stop();
    cache.close();
    pool.close();
  }

  private byte[] fetch(String issuer) throws FetchException {
    fetches.incrementAndGet();
    Object answer = answers.get(issuer);
    if (answer instanceof FetchException e) {
      throw e;
    }
    if (answer instanceof byte[] bytes) {
      return bytes;
    }
    throw new FetchException("status 404");
  }

  private Javalin start(Authenticator authenticator) {
    ReportRecords records = new ReportRecords(pool);
    ArtifactRoutes artifacts = new ArtifactRoutes(store, PublicUrls.relative(), records);
    IssuerKeys keys = new IssuerKeys(this::fetch, Clock.systemUTC(), IssuerKeys.Settings.DEFAULTS);
    ReportRoutes reports =
        new ReportRoutes(
            new ReportIngest(store, records, keys, Clock.systemUTC()),
            artifacts,
            PublicUrls.relative(),
            authenticator);
    return CatalogueServer.create(
            "127.0.0.1",
            0,
            TestHealth.alwaysReady(),
            OpenApiDocument.load(),
            routes -> {
              artifacts.register(routes);
              reports.register(routes);
            })
        .start();
  }

  // --- helpers ---

  private static String token(String sub, boolean publisher) {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, sub);
    if (publisher) {
      claims.put("roles", List.of("ofc:publish"));
    }
    return gateway.es256(claims);
  }

  private byte[] report(String issuer, String id, int variant) {
    return TestReports.sign(key, TestReports.payload(issuer, id, variant));
  }

  private HttpResponse<byte[]> post(byte[] body, String... headers)
      throws IOException, InterruptedException {
    return post(HttpRequest.BodyPublishers.ofByteArray(body), headers);
  }

  private HttpResponse<byte[]> post(HttpRequest.BodyPublisher body, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/v1/reports"))
            .timeout(Duration.ofSeconds(20))
            .POST(body);
    if (headers.length > 0) {
      builder.headers(headers);
    }
    return validated("POST", "/v1/reports", CLIENT.send(builder.build(), ofBytes()));
  }

  private HttpResponse<byte[]> publish(byte[] jws, String... more)
      throws IOException, InterruptedException {
    String[] headers = new String[4 + more.length];
    headers[0] = "Authorization";
    headers[1] = "Bearer " + token("pipeline", true);
    headers[2] = "Content-Type";
    headers[3] = VC;
    System.arraycopy(more, 0, headers, 4, more.length);
    return post(jws, headers);
  }

  private HttpResponse<byte[]> get(String path) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(20))
            .GET()
            .build();
    return validated("GET", path, CLIENT.send(request, ofBytes()));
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

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(response.body());
  }

  private static String code(HttpResponse<byte[]> response) {
    return json(response).get("code").asString();
  }

  private List<String> messages() {
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  private static String sha256(byte[] bytes) throws Exception {
    return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  // --- AC-1, AC-2, AC-16 ---

  @Test
  void storesANewReportAndAnswersAnIdenticalReingestWith200() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);
    String hex = sha256(jws);

    HttpResponse<byte[]> created = publish(jws);

    assertThat(created.statusCode()).isEqualTo(201);
    assertThat(created.headers().firstValue("Location")).contains("/v1/artifacts/sha256/" + hex);
    JsonNode body = json(created);
    assertThat(body.get("artifactType").asString()).isEqualTo("report");
    assertThat(body.get("mediaType").asString()).isEqualTo(VC);
    assertThat(body.get("ids").get(0).asString()).isEqualTo(ID);
    assertThat(body.get("report").get("id").asString()).isEqualTo(ID);
    assertThat(body.get("report").get("issuer").asString()).isEqualTo(ISSUER);
    assertThat(body.get("report").get("kid").asString()).isEqualTo(key.kid());
    assertThat(body.get("report").get("equivocation").asBoolean()).isFalse();

    HttpResponse<byte[]> metadata = get("/v1/artifacts/sha256/" + hex);
    assertThat(json(metadata)).isEqualTo(body);
    assertThat(get("/artifacts/sha256/" + hex).body()).isEqualTo(jws);

    int before = fetches.get();
    HttpResponse<byte[]> again = publish(jws);
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(again.headers().firstValue("Location"))
        .isEqualTo(created.headers().firstValue("Location"));
    assertThat(json(again)).isEqualTo(body);
    assertThat(fetches).hasValue(before);

    assertThat(messages())
        .contains(
            "report.ingested digest="
                + hex
                + " issuer=https://issuer.test/jwks outcome=stored publisher=\"pipeline\"",
            "report.ingested digest="
                + hex
                + " issuer=https://issuer.test/jwks outcome=unchanged publisher=\"pipeline\"");
    String jwsText = new String(jws, StandardCharsets.US_ASCII);
    assertThat(messages()).noneMatch(m -> m.contains(jwsText.substring(0, 20)));
  }

  @Test
  void theMetadataOfOtherTypesHasNoReportObject() throws Exception {
    var result =
        store.store(
            new Publisher("p", null),
            new StoreRequest("profile", "application/json", "https://issuer.test/profiles/1", null),
            new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
    JsonNode body = json(get("/v1/artifacts/sha256/" + result.digest().hex()));
    assertThat(body.has("report")).isFalse();
  }

  // --- AC-13 ---

  @Test
  void flagsBothVariantsOfAnEquivocation() throws Exception {
    HttpResponse<byte[]> first = publish(report(ISSUER, ID, 1));
    HttpResponse<byte[]> second = publish(report(ISSUER, ID, 2));

    assertThat(second.statusCode()).isEqualTo(201);
    assertThat(json(second).get("report").get("equivocation").asBoolean()).isTrue();
    String firstLocation = first.headers().firstValue("Location").orElseThrow();
    assertThat(json(get(firstLocation)).get("report").get("equivocation").asBoolean()).isTrue();
  }

  // --- AC-4, AC-9, AC-11, AC-12, AC-22 ---

  @Test
  void passesOffCoreViolationsThrough() throws Exception {
    TestReports.IssuerKey forger = TestReports.generate(key.kid());
    HttpResponse<byte[]> forged =
        publish(TestReports.sign(forger, TestReports.payload(ISSUER, ID, 1)));

    assertThat(forged.statusCode()).isEqualTo(422);
    JsonNode body = json(forged);
    assertThat(body.get("code").asString()).isEqualTo("REPORT_REJECTED");
    JsonNode violation = body.get("violations").get(0);
    assertThat(violation.get("code").asString()).isEqualTo("INVALID_SIGNATURE");
    assertThat(violation.get("pointer").asString()).isEmpty();
    assertThat(violation.get("message").asString()).isNotEmpty();

    TestReports.IssuerKey other = TestReports.generate("https://issuer.test/keys/unknown");
    HttpResponse<byte[]> unknown =
        publish(TestReports.sign(other, TestReports.payload(ISSUER, ID, 1)));
    assertThat(json(unknown).get("violations").get(0).get("code").asString())
        .isEqualTo("UNKNOWN_KEY");

    assertThat(messages())
        .contains(
            "report.rejected code=REPORT_REJECTED violations=INVALID_SIGNATURE publisher=\"pipeline\"",
            "report.rejected code=REPORT_REJECTED violations=UNKNOWN_KEY publisher=\"pipeline\"");
  }

  @Test
  void answersTheIssuerJwksProblems() throws Exception {
    answers.put(ISSUER, new FetchException("status 404"));
    HttpResponse<byte[]> unusable = publish(report(ISSUER, ID, 1));
    assertThat(unusable.statusCode()).isEqualTo(422);
    assertThat(code(unusable)).isEqualTo("ISSUER_JWKS_UNUSABLE");
    assertThat(unusable.headers().firstValue("Retry-After")).isEmpty();

    String down = "https://down.test/jwks";
    answers.put(down, new FetchException("connection failed", true));
    HttpResponse<byte[]> unavailable = publish(report(down, ID, 1));
    assertThat(unavailable.statusCode()).isEqualTo(503);
    assertThat(code(unavailable)).isEqualTo("ISSUER_JWKS_UNAVAILABLE");
    assertThat(unavailable.headers().firstValue("Retry-After")).contains("10");
    assertThat(json(get("/v1/artifacts?id=" + ID)).get("items")).isEmpty();
  }

  // --- AC-5 ---

  @Test
  void refusesOtherMediaTypesEncodingsAndOversizedBodies() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);
    String bearer = "Bearer " + token("pipeline", true);
    for (String type :
        List.of("application/vc+jwt; charset=utf-8", "application/jwt", "text/plain")) {
      HttpResponse<byte[]> response = post(jws, "Authorization", bearer, "Content-Type", type);
      assertThat(response.statusCode()).as(type).isEqualTo(415);
      assertThat(code(response)).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    }
    assertThat(
            post(jws, "Authorization", bearer, "Content-Type", "Application/VC+JWT").statusCode())
        .isEqualTo(201);
    HttpResponse<byte[]> gzip = publish(report(ISSUER, ID, 2), "Content-Encoding", "gzip");
    assertThat(code(gzip)).isEqualTo("UNSUPPORTED_CONTENT_ENCODING");

    byte[] large = new byte[ReportIngest.MAX_BYTES + 1];
    // Expect: 100-continue, so that the client sends no body the server refuses unread (a body
    // written into a connection the server has already closed ends in a broken pipe)
    HttpResponse<byte[]> tooLarge =
        validated(
            "POST",
            "/v1/reports",
            CLIENT.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/v1/reports"))
                    .timeout(Duration.ofSeconds(20))
                    .expectContinue(true)
                    .header("Authorization", bearer)
                    .header("Content-Type", VC)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(large))
                    .build(),
                ofBytes()));
    assertThat(tooLarge.statusCode()).isEqualTo(413);
    assertThat(code(tooLarge)).isEqualTo("UPLOAD_TOO_LARGE");
    // Without Content-Length: refused as soon as the body passes 1 MiB
    HttpResponse<byte[]> chunked =
        post(
            HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(large)),
            "Authorization",
            bearer,
            "Content-Type",
            VC);
    assertThat(chunked.statusCode()).isEqualTo(413);
    // Exactly 1 MiB passes the size check (and is no JWS)
    HttpResponse<byte[]> limit = publish(new byte[ReportIngest.MAX_BYTES]);
    assertThat(code(limit)).isEqualTo("REPORT_REJECTED");
  }

  @Test
  void checksContentDigest() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);
    String wrong = "sha-256=:" + Base64.getEncoder().encodeToString(new byte[32]) + ":";
    HttpResponse<byte[]> mismatch = publish(jws, "Content-Digest", wrong);
    assertThat(mismatch.statusCode()).isEqualTo(422);
    assertThat(code(mismatch)).isEqualTo("DIGEST_MISMATCH");
    assertThat(code(publish(jws, "Content-Digest", "sha-256=nonsense")))
        .isEqualTo("INVALID_CONTENT_DIGEST");
    String right =
        "sha-256=:"
            + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(jws))
            + ":";
    assertThat(publish(jws, "Content-Digest", right).statusCode()).isEqualTo(201);
  }

  // --- AC-6 ---

  @Test
  void checksTokenAndRoleBeforeTheBody() throws Exception {
    byte[] jws = report(ISSUER, ID, 1);
    assertThat(code(post(jws, "Content-Type", VC))).isEqualTo("AUTHENTICATION_FAILED");
    HttpResponse<byte[]> reader =
        post(
            jws, "Authorization", "Bearer " + token("reader", false), "Content-Type", "text/plain");
    assertThat(reader.statusCode()).isEqualTo(403);
    assertThat(code(reader)).isEqualTo("PUBLISHER_ROLE_REQUIRED");
    assertThat(messages()).contains("report.rejected code=AUTHENTICATION_FAILED");
    assertThat(fetches).hasValue(0);

    app.stop();
    app = start(Authenticator.notConfigured());
    HttpResponse<byte[]> off = post(jws, "Content-Type", VC);
    assertThat(off.statusCode()).isEqualTo(503);
    assertThat(code(off)).isEqualTo("GATEWAY_NOT_CONFIGURED");
  }

  // --- AC-7 ---

  @Test
  void refusesLongIdsAndIdsOfAnotherType() throws Exception {
    HttpResponse<byte[]> longId =
        publish(report(ISSUER, "https://issuer.test/reports/" + "a".repeat(2048), 1));
    assertThat(longId.statusCode()).isEqualTo(422);
    assertThat(code(longId)).isEqualTo("REPORT_ID_NOT_ACCEPTED");

    String profileId = "https://issuer.test/profiles/1";
    store.store(
        new Publisher("p", null),
        new StoreRequest("profile", "application/json", profileId, null),
        new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
    HttpResponse<byte[]> conflict = publish(report(ISSUER, profileId, 1));
    assertThat(conflict.statusCode()).isEqualTo(409);
    assertThat(code(conflict)).isEqualTo("CONFLICTING_ID_TYPE");

    byte[] jws = report(ISSUER, ID, 1);
    store.store(
        new Publisher("p", null),
        new StoreRequest("profile", "application/json", "https://issuer.test/profiles/2", null),
        new ByteArrayInputStream(jws));
    HttpResponse<byte[]> digest = publish(jws);
    assertThat(digest.statusCode()).isEqualTo(409);
    assertThat(code(digest)).isEqualTo("CONFLICTING_DIGEST");
  }
}
