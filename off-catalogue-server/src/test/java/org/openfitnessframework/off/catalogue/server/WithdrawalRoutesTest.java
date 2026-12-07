package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Withdrawals;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-12 over HTTP: PUT and DELETE /v1/artifacts/sha256/{hex}/withdrawal, withdrawnAt in the
 * metadata, DEFINITION_WITHDRAWN, and ARTIFACT_DELETED as 410 on reads and 409 on writes; every
 * response validated against {@code openapi.yaml}.
 */
class WithdrawalRoutesTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());
  private static final String METHOD_ID = "https://example.org/methods/m";
  private static final String CHECK = "https://defs.example/check";
  private static final String PROFILE = "https://profiles.example/p";
  private static final String PURPOSE = "https://purposes.example/p";

  private static EmbeddedPostgres postgres;
  private static int databases;
  private static TestGateway gateway;
  private static int jwksPort;

  @TempDir Path blobs;
  @TempDir Path work;

  private HikariDataSource pool;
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
    String name = "withdrawal_" + ++databases;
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
    ArtifactStore store =
        new ArtifactStore(pool, new FileBlobStore(blobs), Clock.systemUTC(), work);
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
    Authenticator auth =
        Authenticator.gateway(new TokenVerifier(settings, cache::find), Clock.systemUTC());
    ArtifactRoutes artifacts = new ArtifactRoutes(store, PublicUrls.relative());
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, PublicUrls.relative(), auth, UploadSettings.defaults());
    PublicationRoutes publications =
        new PublicationRoutes(
            new DocumentPublication(store), store, artifacts, PublicUrls.relative(), auth);
    WithdrawalRoutes withdrawals =
        new WithdrawalRoutes(new Withdrawals(pool, Clock.systemUTC()), artifacts, auth);
    app =
        CatalogueServer.create(
                "127.0.0.1",
                0,
                TestHealth.alwaysReady(),
                OpenApiDocument.load(),
                routes -> {
                  artifacts.register(routes);
                  uploads.register(routes);
                  publications.register(routes);
                  withdrawals.register(routes);
                })
            .start();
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

  // --- HTTP ---

  private static String token(String sub, boolean publisher) {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, sub);
    if (publisher) {
      claims.put("roles", List.of("ofc:publish"));
    }
    claims.put("name", "Lab " + sub);
    return gateway.es256(claims);
  }

  private HttpResponse<byte[]> send(
      String method, String path, byte @Nullable [] body, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(20))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    if (headers.length > 0) {
      builder.headers(headers);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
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

  private HttpResponse<byte[]> change(String method, String sub, boolean publisher, String hex)
      throws IOException, InterruptedException {
    return send(
        method,
        "/v1/artifacts/sha256/" + hex + "/withdrawal",
        null,
        "Authorization",
        "Bearer " + token(sub, publisher));
  }

  private HttpResponse<byte[]> withdraw(String sub, String hex) throws Exception {
    return change("PUT", sub, true, hex);
  }

  private HttpResponse<byte[]> reinstate(String sub, String hex) throws Exception {
    return change("DELETE", sub, true, hex);
  }

  private HttpResponse<byte[]> upload(String sub, @Nullable String id, String content)
      throws Exception {
    List<String> headers = new ArrayList<>(List.of("Authorization", "Bearer " + token(sub, true)));
    headers.addAll(List.of("Content-Type", "text/plain"));
    return send(
        "POST",
        "/v1/artifacts?artifactType=method"
            + (id == null ? "" : "&id=" + URLEncoder.encode(id, StandardCharsets.UTF_8)),
        bytes(content),
        headers.toArray(String[]::new));
  }

  private HttpResponse<byte[]> publish(String path, String document) throws Exception {
    return send(
        "POST",
        path,
        bytes(document),
        "Authorization",
        "Bearer " + token("publisher-1", true),
        "Content-Type",
        "application/json");
  }

  private HttpResponse<byte[]> get(String path) throws Exception {
    return send("GET", path, null);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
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

  private List<String> logLines() {
    // The event name and its fields as "event key=value …"
    return logs.list.stream()
        .map(e -> {
          StringBuilder line = new StringBuilder(e.getFormattedMessage());
          if (e.getKeyValuePairs() != null) {
            e.getKeyValuePairs()
                .forEach(kv -> line.append(' ').append(kv.key).append('=').append(kv.value));
          }
          return line.toString();
        })
        .toList();
  }

  private String uploadMethod(String sub, String content) throws Exception {
    HttpResponse<byte[]> response = upload(sub, METHOD_ID, content);
    assertThat(response.statusCode()).isEqualTo(201);
    return digest(content);
  }

  // --- tests ---

  @Test
  void theOwnerWithdrawsAndReinstatesAndTheMetadataShowsIt() throws Exception {
    String hex = uploadMethod("publisher-1", "method one");
    HttpResponse<byte[]> withdrawn = withdraw("publisher-1", hex);
    assertThat(withdrawn.statusCode()).isEqualTo(200);
    assertThat(withdrawn.headers().firstValue("Cache-Control")).hasValue("no-store");
    String at = json(withdrawn).path("withdrawnAt").asString();
    assertThat(at).isNotEmpty();
    // AC-1: repeated, same time, logged once
    assertThat(json(withdraw("publisher-1", hex)).path("withdrawnAt").asString()).isEqualTo(at);
    assertThat(logLines().stream().filter(l -> l.startsWith("artifact.withdrawn "))).hasSize(1);
    assertThat(logLines())
        .anySatisfy(l -> assertThat(l).startsWith("artifact.withdrawn").contains("digest=" + hex));
    // AC-8: still served
    assertThat(get("/artifacts/sha256/" + hex).statusCode()).isEqualTo(200);
    assertThat(json(get("/v1/artifacts/sha256/" + hex)).path("withdrawnAt").asString())
        .isEqualTo(at);
    HttpResponse<byte[]> versions =
        get("/v1/artifacts?id=" + URLEncoder.encode(METHOD_ID, StandardCharsets.UTF_8));
    assertThat(json(versions).path("items").get(0).path("withdrawnAt").asString()).isEqualTo(at);
    // AC-2
    HttpResponse<byte[]> reinstated = reinstate("publisher-1", hex);
    assertThat(reinstated.statusCode()).isEqualTo(200);
    assertThat(json(reinstated).has("withdrawnAt")).isFalse();
    assertThat(reinstate("publisher-1", hex).statusCode()).isEqualTo(200);
    assertThat(logLines().stream().filter(l -> l.startsWith("artifact.reinstated "))).hasSize(1);
    assertThat(json(get("/v1/artifacts/sha256/" + hex)).has("withdrawnAt")).isFalse();
  }

  @Test
  void refusalsNameTheirReason() throws Exception {
    String hex = uploadMethod("publisher-1", "method two");
    // AC-20: no token, no role
    HttpResponse<byte[]> anonymous =
        send("PUT", "/v1/artifacts/sha256/" + hex + "/withdrawal", null);
    assertProblem(anonymous, 401, "AUTHENTICATION_FAILED");
    assertProblem(change("PUT", "publisher-1", false, hex), 403, "PUBLISHER_ROLE_REQUIRED");
    // AC-3: another publisher
    assertProblem(withdraw("publisher-2", hex), 403, "WITHDRAWAL_NOT_PERMITTED");
    assertProblem(reinstate("publisher-2", hex), 403, "WITHDRAWAL_NOT_PERMITTED");
    assertThat(logLines())
        .anySatisfy(l ->
            assertThat(l).startsWith("artifact.withdrawal_rejected code=WITHDRAWAL_NOT_PERMITTED"));
    // AC-4
    assertProblem(withdraw("publisher-1", "0".repeat(64)), 404, "ARTIFACT_NOT_FOUND");
    assertProblem(withdraw("publisher-1", "XYZ"), 400, "INVALID_DIGEST");
    assertThat(json(get("/v1/artifacts/sha256/" + hex)).has("withdrawnAt")).isFalse();
    assertThat(String.join("\n", logLines())).doesNotContain("Bearer").doesNotContain("eyJ");
  }

  @Test
  void aNewProfileMayNotPinAWithdrawnDefinition() throws Exception {
    String check = definition(CHECK, "1");
    assertThat(publish("/v1/definitions", check).statusCode()).isEqualTo(201);
    String checkDigest = digest(check);
    assertThat(withdraw("publisher-1", checkDigest).statusCode()).isEqualTo(200);
    String document =
        profile(PROFILE, "1", PURPOSE, List.of(requirement("r1", CHECK, checkDigest, "{}")));
    HttpResponse<byte[]> refused = publish("/v1/profiles", document);
    assertProblem(refused, 422, "DEFINITION_WITHDRAWN");
    assertThat(json(refused).path("violations").get(0).path("pointer").asString())
        .isEqualTo("/requirements/0/statement/definition");
    assertThat(reinstate("publisher-1", checkDigest).statusCode()).isEqualTo(200);
    assertThat(publish("/v1/profiles", document).statusCode()).isEqualTo(201);
  }

  @Test
  void aDeletedDigestAnswers410OnReadsAnd409OnWrites() throws Exception {
    String hex = uploadMethod("publisher-1", "method three");
    String check = definition(CHECK, "1");
    assertThat(publish("/v1/definitions", check).statusCode()).isEqualTo(201);
    LegalDeletion deletion = new LegalDeletion(pool, Clock.systemUTC());
    FileBlobStore blobStore = new FileBlobStore(blobs);
    deletion.delete(new Sha256(hex), DeletionReason.PERSONAL_DATA, blobStore);
    deletion.delete(new Sha256(digest(check)), DeletionReason.COPYRIGHT, blobStore);

    // AC-12
    for (String path :
        List.of(
            "/artifacts/sha256/" + hex,
            "/v1/artifacts/sha256/" + hex,
            "/v1/artifacts/resolve?id="
                + URLEncoder.encode(METHOD_ID, StandardCharsets.UTF_8)
                + "&digest="
                + hex)) {
      HttpResponse<byte[]> gone = get(path);
      assertProblem(gone, 410, "ARTIFACT_DELETED");
      assertThat(json(gone).path("reason").asString()).isEqualTo("personal-data");
      assertThat(json(gone).path("deletedAt").asString()).isNotEmpty();
      assertThat(new String(gone.body(), StandardCharsets.UTF_8)).doesNotContain("method three");
    }
    assertThat(send("HEAD", "/artifacts/sha256/" + hex, null).statusCode()).isEqualTo(410);
    assertProblem(withdraw("publisher-1", hex), 410, "ARTIFACT_DELETED");
    // AC-13: the version list no longer names it
    HttpResponse<byte[]> versions =
        get("/v1/artifacts?id=" + URLEncoder.encode(METHOD_ID, StandardCharsets.UTF_8));
    assertThat(versions.statusCode()).isIn(200, 404);
    if (versions.statusCode() == 200) {
      assertThat(json(versions).path("items").size()).isZero();
    }

    // AC-16: every write of the bytes is refused with the tombstone
    HttpResponse<byte[]> again =
        upload("publisher-2", "https://example.org/methods/other", "method three");
    assertProblem(again, 409, "ARTIFACT_DELETED");
    assertThat(json(again).path("reason").asString()).isEqualTo("personal-data");
    HttpResponse<byte[]> republished = publish("/v1/definitions", check);
    assertProblem(republished, 409, "ARTIFACT_DELETED");
    assertThat(json(republished).path("reason").asString()).isEqualTo("copyright");
    // EC-5: lifted, stored again
    deletion.lift(new Sha256(hex));
    assertThat(upload("publisher-1", METHOD_ID, "method three").statusCode()).isEqualTo(201);
    assertThat(get("/artifacts/sha256/" + hex).statusCode()).isEqualTo(200);
  }
}
