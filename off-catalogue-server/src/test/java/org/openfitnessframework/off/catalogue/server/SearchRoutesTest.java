package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Withdrawals;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GET /v1/reports, POST /v1/reports/search and GET /v1/profiles in the process (PROJ-8 AC-5 to
 * AC-16, AC-19, AC-22, EC-2, EC-4, EC-5), every response validated against {@code openapi.yaml}.
 */
class SearchRoutesTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());
  private static final Publisher PUBLISHER = new Publisher("pipeline", "Pipeline");
  private static final String ISSUER = "https://issuer.test/jwks";
  private static final String ASSET = "https://data.example/buildings";
  private static final String CHECK = "https://defs.example/check";
  private static final String OTHER = "https://defs.example/other";
  private static final String PURPOSE = "https://purposes.example/planning";
  private static final String PROFILE = "https://profiles.example/planning";

  private static EmbeddedPostgres postgres;
  private static int databases;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private Javalin app;
  private ReportIngest ingest;
  private DocumentPublication publication;
  private final TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");
  private final Map<String, byte[]> jwks = new ConcurrentHashMap<>();
  private String checkDigest;
  private String otherDigest;
  private String profileDigest;
  private String positive;
  private String negative;
  private String elsewhere;
  private SearchFixtures.Subject s1;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  /** A clock that moves one second on every read. */
  private static final class TickingClock extends Clock {
    private Instant now = Instant.parse("2026-12-06T12:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public synchronized Instant instant() {
      now = now.plusSeconds(1);
      return now;
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    String name = "search_" + ++databases;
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
    Clock clock = new TickingClock();
    ArtifactStore store = new ArtifactStore(pool, new FileBlobStore(blobs), clock, temp);
    jwks.put(ISSUER, TestReports.jwksOf(key));
    IssuerKeys keys =
        new IssuerKeys(
            issuer -> {
              byte[] document = jwks.get(issuer);
              if (document == null) {
                throw new FetchException("status 404");
              }
              return document;
            },
            Clock.systemUTC(),
            IssuerKeys.Settings.DEFAULTS);
    ingest = new ReportIngest(store, new ReportRecords(pool), keys, clock);
    publication = new DocumentPublication(store);
    SearchRoutes routes =
        new SearchRoutes(new ReportSearch(pool), new ProfileSearch(pool), PublicUrls.relative());
    app =
        CatalogueServer.create(
                "127.0.0.1", 0, TestHealth.alwaysReady(), OpenApiDocument.load(), routes::register)
            .start();
    seed();
  }

  @AfterEach
  void tearDown() {
    app.stop();
    pool.close();
  }

  /** Two definitions, a profile, three reports: a positive and a negative one about s1. */
  private void seed() {
    String check = definition(CHECK, "1");
    String other = definition(OTHER, "1");
    checkDigest = digest(check);
    otherDigest = digest(other);
    publication.publishDefinition(PUBLISHER, bytes(check), null);
    publication.publishDefinition(PUBLISHER, bytes(other), null);
    profileDigest =
        publication
            .publishProfile(
                PUBLISHER,
                bytes(
                    profile(
                        PROFILE,
                        "1",
                        PURPOSE,
                        List.of(
                            requirement("dataset", CHECK, checkDigest, "{\"dataset\":\"x\"}"),
                            requirement("other", OTHER, otherDigest, "{}")))),
                null)
            .digest()
            .hex();
    s1 =
        new SearchFixtures.Subject(
            ASSET,
            ASSET + "/geopackage",
            ASSET + "/snapshots/2026-11-01?part=1&x=a+b",
            "content",
            digest("s1"));
    positive =
        report(
            "https://issuer.test/r/1",
            s1,
            record("a", CHECK, checkDigest, "{\"dataset\":\"x\",\"n\":1}", "earl:passed"),
            record("b", CHECK, checkDigest, "{\"dataset\":\"x\"}", "earl:passed"));
    negative =
        report("https://issuer.test/r/2", s1, record("a", OTHER, otherDigest, "{}", "earl:failed"));
    elsewhere =
        report(
            "https://issuer.test/r/3",
            SearchFixtures.Subject.of(ASSET, "s2"),
            record("a", CHECK, checkDigest, "{\"dataset\":\"x\"}", "earl:passed"));
  }

  private String report(String id, SearchFixtures.Subject subject, String... records) {
    byte[] jws = TestReports.sign(key, payload(ISSUER, id, subject, List.of(records)));
    return ingest.ingest(PUBLISHER, jws, null).artifact().digest().hex();
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String enc(String value) {
    return PublicUrls.encode(value);
  }

  // --- HTTP ---

  private HttpResponse<byte[]> get(String pathAndQuery) throws Exception {
    HttpResponse<byte[]> response =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + pathAndQuery))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
    List<String> errors =
        CONTRACT.validate(
            "GET",
            URI.create(pathAndQuery).getRawPath(),
            response.statusCode(),
            response.headers(),
            response.body());
    assertThat(errors).as("OpenAPI contract of GET %s", pathAndQuery).isEmpty();
    wording(response);
    return response;
  }

  private HttpResponse<byte[]> post(String body, String... headers) throws Exception {
    return post(bytes(body), headers);
  }

  private HttpResponse<byte[]> post(byte[] body, String... headers) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/v1/reports/search"))
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    if (headers.length == 0) {
      request.header("Content-Type", "application/json");
    }
    for (int i = 0; i < headers.length; i += 2) {
      request.header(headers[i], headers[i + 1]);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    List<String> errors =
        CONTRACT.validate(
            "POST",
            "/v1/reports/search",
            response.statusCode(),
            response.headers(),
            response.body());
    assertThat(errors).as("OpenAPI contract of POST").isEmpty();
    wording(response);
    return response;
  }

  /** AC-22: no wording of validity, trust or fitness; no publisher sub or label. */
  private static void wording(HttpResponse<byte[]> response) {
    String text =
        new String(response.body(), StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
    for (String word :
        List.of("verified", "trusted", "trust\"", "\"valid\"", "fitness", "\"sub\"", "pipeline")) {
      assertThat(text).doesNotContain(word);
    }
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static List<String> digests(JsonNode body) {
    List<String> digests = new ArrayList<>();
    body.path("items").forEach(item -> digests.add(item.path("digest").path("value").asString()));
    return digests;
  }

  private List<String> reports(String query) throws Exception {
    HttpResponse<byte[]> response = get("/v1/reports" + query);
    assertThat(response.statusCode()).as(query).isEqualTo(200);
    return digests(json(response));
  }

  private void problem(String pathAndQuery, int status, String code) throws Exception {
    HttpResponse<byte[]> response = get(pathAndQuery);
    assertThat(response.statusCode()).as(pathAndQuery).isEqualTo(status);
    assertThat(json(response).path("code").asString()).as(pathAndQuery).isEqualTo(code);
  }

  /** Follows every next link; checks that Link and next agree. */
  private List<String> collect(String first) throws Exception {
    List<String> all = new ArrayList<>();
    String url = first;
    int pages = 0;
    while (url != null && pages++ < 50) {
      HttpResponse<byte[]> response = get(url);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      all.addAll(digests(body));
      @Nullable String next = body.has("next") ? body.path("next").asString() : null;
      if (next == null) {
        assertThat(response.headers().firstValue("Link")).isEmpty();
      } else {
        assertThat(response.headers().firstValue("Link")).hasValue("<" + next + ">; rel=\"next\"");
      }
      url = next;
    }
    return all;
  }

  // --- GET /v1/reports ---

  @Test
  void findsReportsBySnapshotWithEncodedValuesIncludingTheNegativeOne() throws Exception {
    assertThat(reports("?snapshotId=" + enc(s1.snapshotId()))).containsExactly(negative, positive);
    assertThat(reports("?assetId=" + enc(ASSET))).containsExactly(elsewhere, negative, positive);
    assertThat(reports("?digest=" + s1.digest())).containsExactly(negative, positive);
    assertThat(reports("?digest=" + s1.digest() + "&digestKind=manifest")).isEmpty();
    assertThat(
            reports("?representationId=" + enc(s1.representationId()) + "&issuer=" + enc(ISSUER)))
        .containsExactly(elsewhere, negative, positive);
    assertThat(reports("?issuer=" + enc("https://other.test/jwks"))).isEmpty();
    assertThat(reports("")).containsExactly(elsewhere, negative, positive);
  }

  @Test
  void anItemHasTheIndexedFieldsAndStatementsButNoOutcome() throws Exception {
    JsonNode body = json(get("/v1/reports?snapshotId=" + enc(s1.snapshotId()) + "&limit=1"));
    JsonNode item = body.path("items").get(0);
    List<String> names = new ArrayList<>(item.propertyNames());
    Collections.sort(names);
    assertThat(names)
        .containsExactly(
            "assessmentEndedAt",
            "digest",
            "equivocation",
            "href",
            "id",
            "issuedAt",
            "issuer",
            "kid",
            "statements",
            "statementsTruncated",
            "subject",
            "validFrom",
            "validUntil");
    assertThat(item.path("id").asString()).isEqualTo("https://issuer.test/r/2");
    assertThat(item.path("href").asString()).isEqualTo("/artifacts/sha256/" + negative);
    assertThat(item.path("kid").asString()).isEqualTo(key.kid());
    assertThat(item.path("equivocation").asBoolean()).isFalse();
    assertThat(item.path("subject").path("snapshotId").asString()).isEqualTo(s1.snapshotId());
    assertThat(item.path("subject").path("digest").path("value").asString()).isEqualTo(s1.digest());
    assertThat(item.path("issuedAt").asString()).isEqualTo("2026-11-02T10:00:00Z");
    assertThat(item.path("assessmentEndedAt").asString()).isEqualTo("2026-11-02T09:58:12Z");
    assertThat(item.path("statements").toString())
        .isEqualTo(
            "[{\"definition\":{\"id\":\""
                + OTHER
                + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + otherDigest
                + "\"}},\"parameters\":{}}]");
    assertThat(new String(get("/v1/reports").body(), StandardCharsets.UTF_8))
        .doesNotContain("earl:")
        .doesNotContain("outcome");
  }

  @Test
  void findsReportsByDefinitionDigestAndParameters() throws Exception {
    assertThat(reports("?definition=" + enc(CHECK))).containsExactly(elsewhere, positive);
    assertThat(reports("?definition=" + enc(CHECK) + "&definitionDigest=" + checkDigest))
        .containsExactly(elsewhere, positive);
    // EC-2: other key order and whitespace
    assertThat(
            reports(
                "?definition="
                    + enc(CHECK)
                    + "&parameters="
                    + enc("{ \"n\" : 1, \"dataset\":\"x\" }")))
        .containsExactly(positive);
    assertThat(reports("?definition=" + enc(CHECK) + "&parameters=" + enc("{\"dataset\":\"y\"}")))
        .isEmpty();
    assertThat(reports("?definition=" + enc(OTHER) + "&snapshotId=" + enc(s1.snapshotId())))
        .containsExactly(negative);
  }

  @Test
  void findsReportsByAHeldProfileWithMatches() throws Exception {
    HttpResponse<byte[]> response =
        get(
            "/v1/reports?profile="
                + enc(PROFILE)
                + "&profileDigest="
                + profileDigest
                + "&snapshotId="
                + enc(s1.snapshotId()));
    JsonNode body = json(response);
    assertThat(digests(body)).containsExactly(negative, positive);
    assertThat(body.path("items").get(0).path("matches").toString()).isEqualTo("[\"other\"]");
    assertThat(body.path("items").get(1).path("matches").toString()).isEqualTo("[\"dataset\"]");
    problem(
        "/v1/reports?profile=" + enc(PROFILE + "/x") + "&profileDigest=" + profileDigest,
        404,
        "PROFILE_NOT_FOUND");
    // EC-4: a held profile without matches
    String lonely =
        publication
            .publishProfile(
                PUBLISHER,
                bytes(
                    profile(
                        PROFILE,
                        "2",
                        PURPOSE,
                        List.of(requirement("r", CHECK, checkDigest, "{\"dataset\":\"z\"}")))),
                null)
            .digest()
            .hex();
    assertThat(reports("?profile=" + enc(PROFILE) + "&profileDigest=" + lonely)).isEmpty();
  }

  @Test
  void pagesWithLimitOneThroughNextAndLink() throws Exception {
    assertThat(collect("/v1/reports?limit=1")).containsExactly(elsewhere, negative, positive);
    assertThat(
            collect(
                "/v1/reports?limit=1&definition="
                    + enc(CHECK)
                    + "&parameters="
                    + enc("{\"dataset\":\"x\"}")))
        .containsExactly(elsewhere, positive);
    assertThat(
            collect(
                "/v1/reports?limit=1&profile=" + enc(PROFILE) + "&profileDigest=" + profileDigest))
        .containsExactly(elsewhere, negative, positive);
  }

  @Test
  void refusesInvalidParameters() throws Exception {
    String hex = "a".repeat(64);
    String tooLong = "https://x.example/" + "a".repeat(2048);
    problem("/v1/reports?digest=ABC", 400, "INVALID_DIGEST");
    problem("/v1/reports?digest=" + hex + "&digest=" + hex, 400, "INVALID_DIGEST");
    problem("/v1/reports?digestKind=content", 400, "MISSING_PARAMETER");
    problem("/v1/reports?digestKind=other&digest=" + hex, 400, "INVALID_DIGEST_KIND");
    problem("/v1/reports?snapshotId=" + tooLong, 400, "INVALID_FILTER");
    problem("/v1/reports?snapshotId=", 400, "INVALID_FILTER");
    problem("/v1/reports?assetId=a&assetId=b", 400, "INVALID_FILTER");
    problem("/v1/reports?representationId=%FF", 400, "INVALID_FILTER");
    problem("/v1/reports?issuer=" + tooLong, 400, "INVALID_ISSUER");
    problem("/v1/reports?definition=" + tooLong, 400, "INVALID_ARTIFACT_ID");
    problem("/v1/reports?definitionDigest=" + hex, 400, "MISSING_PARAMETER");
    problem("/v1/reports?definition=" + enc(CHECK) + "&definitionDigest=x", 400, "INVALID_DIGEST");
    problem("/v1/reports?parameters=" + enc("{}"), 400, "MISSING_PARAMETER");
    problem(
        "/v1/reports?definition=" + enc(CHECK) + "&parameters=" + enc("[1]"),
        400,
        "INVALID_PARAMETERS");
    problem(
        "/v1/reports?definition=" + enc(CHECK) + "&parameters=" + enc("{\"a\":1,\"a\":2}"),
        400,
        "INVALID_PARAMETERS");
    problem("/v1/reports?definition=" + enc(CHECK) + "&parameters=nope", 400, "INVALID_PARAMETERS");
    problem("/v1/reports?profile=" + enc(PROFILE), 400, "MISSING_PARAMETER");
    problem("/v1/reports?profileDigest=" + hex, 400, "MISSING_PARAMETER");
    problem("/v1/reports?profile=" + tooLong + "&profileDigest=" + hex, 400, "INVALID_ARTIFACT_ID");
    problem("/v1/reports?limit=0", 400, "INVALID_LIMIT");
    problem("/v1/reports?limit=1001", 400, "INVALID_LIMIT");
    problem("/v1/reports?cursor=", 400, "INVALID_CURSOR");
    problem("/v1/reports?cursor=nope", 400, "INVALID_CURSOR");
    String next = json(get("/v1/reports?limit=1")).path("next").asString();
    String cursor = next.substring(next.indexOf("cursor=") + 7);
    problem(
        "/v1/reports?limit=1&issuer=" + enc(ISSUER) + "&cursor=" + cursor, 400, "INVALID_CURSOR");
  }

  // --- POST /v1/reports/search ---

  private String statement(String definition, String digest, String parameters) {
    return "{\"definition\":{\"id\":\""
        + definition
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + digest
        + "\"}},\"parameters\":"
        + parameters
        + "}";
  }

  @Test
  void searchesByStatementsWithoutTokenAndPagesWithTheCursorInTheBody() throws Exception {
    String statements =
        "["
            + statement(OTHER, otherDigest, "{}")
            + ","
            + statement(CHECK, checkDigest, "{\"dataset\" : \"x\"}")
            + "]";
    HttpResponse<byte[]> response =
        post("{\"statements\":" + statements + ",\"snapshotId\":\"" + s1.snapshotId() + "\"}");
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json(response);
    assertThat(digests(body)).containsExactly(negative, positive);
    assertThat(body.path("items").get(0).path("matches").toString()).isEqualTo("[0]");
    assertThat(body.path("items").get(1).path("matches").toString()).isEqualTo("[1]");
    assertThat(body.has("next")).isFalse();

    List<String> seen = new ArrayList<>();
    String cursor = null;
    do {
      String request =
          "{\"statements\":"
              + statements
              + ",\"limit\":1"
              + (cursor == null ? "" : ",\"cursor\":\"" + cursor + "\"")
              + "}";
      JsonNode page = json(post(request));
      seen.addAll(digests(page));
      cursor = page.has("next") ? page.path("next").asString() : null;
    } while (cursor != null);
    assertThat(seen).containsExactly(elsewhere, negative, positive);
  }

  private void invalid(String body, String code, String pointer) throws Exception {
    HttpResponse<byte[]> response = post(body);
    assertThat(response.statusCode()).as(body).isEqualTo(400);
    JsonNode problem = json(response);
    assertThat(problem.path("code").asString()).isEqualTo("INVALID_SEARCH");
    List<String> violations = new ArrayList<>();
    problem
        .path("violations")
        .forEach(
            v -> violations.add(v.path("code").asString() + " " + v.path("pointer").asString()));
    assertThat(violations).as(body).contains(code + " " + pointer);
  }

  @Test
  void refusesInvalidBodiesWithViolations() throws Exception {
    String ok = statement(CHECK, checkDigest, "{}");
    invalid("[1]", "NOT_AN_OBJECT", "");
    invalid("{\"statements\":[" + ok + "],\"statements\":[]}", "DUPLICATE_MEMBER", "/statements");
    invalid("{}", "MISSING_MEMBER", "/statements");
    invalid("{\"statements\":{}}", "NOT_AN_ARRAY", "/statements");
    invalid("{\"statements\":[]}", "STATEMENT_COUNT", "/statements");
    invalid(
        "{\"statements\":[" + String.join(",", Collections.nCopies(1001, ok)) + "]}",
        "STATEMENT_COUNT",
        "/statements");
    invalid("{\"statements\":[" + ok + "],\"snapshotID\":\"x\"}", "UNKNOWN_MEMBER", "/snapshotID");
    invalid("{\"statements\":[" + ok + "],\"assetId\":1}", "INVALID_VALUE", "/assetId");
    invalid("{\"statements\":[" + ok + "],\"digest\":\"x\"}", "INVALID_DIGEST", "/digest");
    invalid(
        "{\"statements\":[" + ok + "],\"digestKind\":\"content\"}", "MISSING_MEMBER", "/digest");
    invalid(
        "{\"statements\":[" + ok + "],\"digestKind\":\"x\",\"digest\":\"" + "a".repeat(64) + "\"}",
        "INVALID_DIGEST_KIND",
        "/digestKind");
    invalid("{\"statements\":[" + ok + "],\"limit\":0}", "INVALID_LIMIT", "/limit");
    invalid("{\"statements\":[" + ok + "],\"limit\":\"5\"}", "INVALID_LIMIT", "/limit");
    invalid("{\"statements\":[" + ok + "],\"cursor\":\"nope\"}", "INVALID_CURSOR", "/cursor");
    HttpResponse<byte[]> bad = post("{\"statements\":[" + ok + ",{\"definition\":{}}]}");
    assertThat(bad.statusCode()).isEqualTo(400);
    assertThat(json(bad).path("violations").get(0).path("pointer").asString())
        .startsWith("/statements/1");
    // A cursor of another body
    String two =
        statement(OTHER, otherDigest, "{}")
            + ","
            + statement(CHECK, checkDigest, "{\"dataset\":\"x\"}");
    String cursor =
        json(post("{\"statements\":[" + two + "],\"limit\":1}")).path("next").asString();
    assertThat(cursor).isNotEmpty();
    invalid(
        "{\"statements\":["
            + two
            + "],\"limit\":1,\"issuer\":\""
            + ISSUER
            + "\",\"cursor\":\""
            + cursor
            + "\"}",
        "INVALID_CURSOR",
        "/cursor");
    invalid(
        "{\"statements\":[" + two + "],\"limit\":1,\"cursor\":\"\"}", "INVALID_VALUE", "/cursor");
  }

  @Test
  void refusesLargeBodiesAndOtherMediaTypes() throws Exception {
    byte[] large = new byte[SearchRoutes.MAX_BODY_BYTES + 1];
    java.util.Arrays.fill(large, (byte) ' ');
    HttpResponse<byte[]> tooLarge = post(large);
    assertThat(tooLarge.statusCode()).isEqualTo(413);
    assertThat(json(tooLarge).path("code").asString()).isEqualTo("UPLOAD_TOO_LARGE");
    HttpResponse<byte[]> text = post("{}", "Content-Type", "text/plain");
    assertThat(text.statusCode()).isEqualTo(415);
    assertThat(json(text).path("code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    HttpResponse<byte[]> gzip =
        post("{}", "Content-Type", "application/json", "Content-Encoding", "gzip");
    assertThat(gzip.statusCode()).isEqualTo(415);
    assertThat(json(gzip).path("code").asString()).isEqualTo("UNSUPPORTED_CONTENT_ENCODING");
    HttpResponse<byte[]> charset =
        post(
            "{\"statements\":[" + statement(OTHER, otherDigest, "{}") + "]}",
            "Content-Type",
            "application/json; charset=utf-8");
    assertThat(charset.statusCode()).isEqualTo(200);
  }

  // --- GET /v1/profiles ---

  @Test
  void findsProfilesByPurposeAndDefinition() throws Exception {
    String second =
        publication
            .publishProfile(
                PUBLISHER,
                bytes(
                    profile(
                        PROFILE + "/b",
                        "1",
                        "https://purposes.example/other",
                        List.of(requirement("r", OTHER, otherDigest, "{}")))),
                null)
            .digest()
            .hex();
    JsonNode body = json(get("/v1/profiles"));
    assertThat(digests(body)).containsExactly(second, profileDigest);
    JsonNode item = body.path("items").get(1);
    assertThat(item.path("id").asString()).isEqualTo(PROFILE);
    assertThat(item.path("href").asString()).isEqualTo("/artifacts/sha256/" + profileDigest);
    assertThat(item.path("version").asString()).isEqualTo("1");
    assertThat(item.path("name").asString()).isEqualTo("Profile 1");
    assertThat(item.path("purpose").path("id").asString()).isEqualTo(PURPOSE);
    assertThat(item.path("definitions").size()).isEqualTo(2);
    assertThat(item.path("definitions").get(0).path("id").asString()).isEqualTo(CHECK);
    assertThat(digests(json(get("/v1/profiles?purpose=" + enc(PURPOSE)))))
        .containsExactly(profileDigest);
    assertThat(digests(json(get("/v1/profiles?definition=" + enc(OTHER)))))
        .containsExactly(second, profileDigest);
    assertThat(
            digests(
                json(
                    get(
                        "/v1/profiles?definition="
                            + enc(CHECK)
                            + "&definitionDigest="
                            + checkDigest
                            + "&purpose="
                            + enc(PURPOSE)))))
        .containsExactly(profileDigest);
    assertThat(digests(json(get("/v1/profiles?purpose=" + enc("https://none.example"))))).isEmpty();
    assertThat(collect("/v1/profiles?limit=1")).containsExactly(second, profileDigest);
    problem("/v1/profiles?definitionDigest=" + checkDigest, 400, "MISSING_PARAMETER");
    problem("/v1/profiles?definition=" + enc(CHECK) + "&definitionDigest=x", 400, "INVALID_DIGEST");
    problem("/v1/profiles?purpose=", 400, "INVALID_FILTER");
    problem("/v1/profiles?definition=a&definition=b", 400, "INVALID_ARTIFACT_ID");
    problem("/v1/profiles?limit=x", 400, "INVALID_LIMIT");
    problem("/v1/profiles?cursor=x", 400, "INVALID_CURSOR");
  }

  @Test
  void aStoredReportIsFoundByTheNextSearch() throws Exception {
    String fresh =
        report(
            "https://issuer.test/r/9",
            s1,
            record("a", CHECK, checkDigest, "{\"fresh\":true}", "earl:passed"));
    assertThat(reports("?definition=" + enc(CHECK) + "&parameters=" + enc("{\"fresh\":true}")))
        .containsExactly(fresh);
  }

  @Test
  void answersTheDocumentedErrorWhenTheDatabaseIsGone() throws Exception {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute("DROP TABLE profile_definition");
    }
    HttpResponse<byte[]> response = get("/v1/profiles");
    assertThat(response.statusCode()).isEqualTo(500);
  }

  // --- PROJ-12 ---

  private Withdrawals withdrawals() {
    return new Withdrawals(pool, Clock.systemUTC());
  }

  @Test
  void withdrawnReportsAreHiddenUnlessIncluded() throws Exception {
    withdrawals().withdraw("pipeline", new Sha256(negative));
    // AC-6
    assertThat(reports("")).containsExactlyInAnyOrder(positive, elsewhere);
    assertThat(reports("?withdrawn=exclude")).containsExactlyInAnyOrder(positive, elsewhere);
    HttpResponse<byte[]> included = get("/v1/reports?withdrawn=include");
    assertThat(digests(json(included))).containsExactlyInAnyOrder(positive, negative, elsewhere);
    json(included)
        .path("items")
        .forEach(item -> {
          boolean withdrawn = item.path("digest").path("value").asString().equals(negative);
          assertThat(item.has("withdrawnAt")).isEqualTo(withdrawn);
        });
    assertThat(reports("?snapshotId=" + enc(s1.snapshotId()))).containsExactly(positive);
    // The POST body knows the member too
    String statements = "[" + statement(OTHER, otherDigest, "{}") + "]";
    HttpResponse<byte[]> body =
        post("{\"statements\":" + statements + ",\"withdrawn\":\"include\"}");
    assertThat(digests(json(body))).containsExactly(negative);
    assertThat(digests(json(post("{\"statements\":" + statements + "}")))).isEmpty();
  }

  @Test
  void anInvalidWithdrawnValueIsRefused() throws Exception {
    problem("/v1/reports?withdrawn=all", 400, "INVALID_WITHDRAWN");
    problem("/v1/profiles?withdrawn=yes", 400, "INVALID_WITHDRAWN");
    HttpResponse<byte[]> response =
        post(
            "{\"statements\":["
                + statement(OTHER, otherDigest, "{}")
                + "],\"withdrawn\":\"maybe\"}");
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(json(response).path("violations").get(0).path("code").asString())
        .isEqualTo("INVALID_WITHDRAWN");
    assertThat(json(response).path("violations").get(0).path("pointer").asString())
        .isEqualTo("/withdrawn");
  }

  @Test
  void theNextLinkKeepsWithdrawnAndACursorOfTheOtherValueIsRefused() throws Exception {
    withdrawals().withdraw("pipeline", new Sha256(negative));
    HttpResponse<byte[]> first = get("/v1/reports?withdrawn=include&limit=1");
    String next = json(first).path("next").asString();
    assertThat(next).contains("withdrawn=include");
    assertThat(collect("/v1/reports?withdrawn=include&limit=1")).hasSize(3);
    String cursor = next.substring(next.indexOf("cursor=") + 7).split("&", -1)[0];
    problem("/v1/reports?limit=1&cursor=" + cursor, 400, "INVALID_CURSOR");
  }

  @Test
  void aWithdrawnProfileIsHiddenButStillFiltersAndADeletedOneIsGone() throws Exception {
    withdrawals().withdraw("pipeline", new Sha256(profileDigest));
    HttpResponse<byte[]> hidden = get("/v1/profiles");
    assertThat(digests(json(hidden))).isEmpty();
    HttpResponse<byte[]> included = get("/v1/profiles?withdrawn=include");
    assertThat(digests(json(included))).containsExactly(profileDigest);
    assertThat(json(included).path("items").get(0).has("withdrawnAt")).isTrue();
    String filter = "?profile=" + enc(PROFILE) + "&profileDigest=" + profileDigest;
    assertThat(reports(filter)).isNotEmpty();
    // AC-12: after a legal deletion the filter answers 410 with the tombstone
    new LegalDeletion(pool, Clock.systemUTC())
        .delete(new Sha256(profileDigest), DeletionReason.COURT_ORDER, new FileBlobStore(blobs));
    HttpResponse<byte[]> gone = get("/v1/reports" + filter);
    assertThat(gone.statusCode()).isEqualTo(410);
    assertThat(json(gone).path("code").asString()).isEqualTo("ARTIFACT_DELETED");
    assertThat(json(gone).path("reason").asString()).isEqualTo("court-order");
    assertThat(json(gone).path("deletedAt").asString()).isNotEmpty();
  }
}
