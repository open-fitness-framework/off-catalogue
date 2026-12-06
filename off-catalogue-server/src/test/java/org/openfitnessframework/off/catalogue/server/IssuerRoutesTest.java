package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GET /v1/issuers in the process (PROJ-9 AC-2, AC-3, AC-7 to AC-12, AC-15, EC-4, EC-5). */
class IssuerRoutesTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());
  private static final Instant T0 = Instant.parse("2026-11-02T09:15:00.123456Z");
  private static final Instant T1 = Instant.parse("2026-12-06T12:00:00Z");

  private static EmbeddedPostgres postgres;
  private static int databases;

  private HikariDataSource pool;
  private Javalin app;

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
    String name = "issuers_" + ++databases;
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
    start(PublicUrls.relative());
  }

  private void start(PublicUrls urls) {
    IssuerRoutes issuers = new IssuerRoutes(new IssuerDirectory(pool), urls);
    app =
        CatalogueServer.create(
                "127.0.0.1", 0, TestHealth.alwaysReady(), OpenApiDocument.load(), issuers::register)
            .start();
  }

  @AfterEach
  void tearDown() {
    app.stop();
    pool.close();
  }

  // --- helpers ---

  private void entry(String issuer, Instant first, Instant last, long count) throws SQLException {
    try (Connection c = pool.getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO issuer_entry (issuer, first_report_at, last_report_at, report_count)"
                    + " VALUES (?, ?, ?, ?)")) {
      ps.setString(1, issuer);
      ps.setObject(2, OffsetDateTime.ofInstant(first, ZoneOffset.UTC));
      ps.setObject(3, OffsetDateTime.ofInstant(last, ZoneOffset.UTC));
      ps.setLong(4, count);
      ps.executeUpdate();
    }
  }

  private void kid(String issuer, String kid, Instant first, Instant last) throws SQLException {
    try (Connection c = pool.getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO issuer_kid (issuer, kid_key, kid, first_report_at, last_report_at)"
                    + " VALUES (?, ?, ?, ?, ?)")) {
      ps.setString(1, issuer);
      ps.setString(2, Sha256.of(kid.getBytes(StandardCharsets.UTF_8)).hex());
      ps.setString(3, kid);
      ps.setObject(4, OffsetDateTime.ofInstant(first, ZoneOffset.UTC));
      ps.setObject(5, OffsetDateTime.ofInstant(last, ZoneOffset.UTC));
      ps.executeUpdate();
    }
  }

  private void listed(String... issuers) throws SQLException {
    for (String issuer : issuers) {
      entry(issuer, T0, T1, 1);
      kid(issuer, issuer + "/keys/1", T0, T1);
    }
  }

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
    return response;
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static List<String> issuers(JsonNode body) {
    List<String> issuers = new ArrayList<>();
    body.path("items").forEach(item -> issuers.add(item.path("issuer").asString()));
    return issuers;
  }

  /** Follows every next link from a first page; checks that Link and next agree. */
  private List<String> collect(String first) throws Exception {
    List<String> all = new ArrayList<>();
    String url = first;
    int pages = 0;
    while (url != null && pages++ < 50) {
      HttpResponse<byte[]> response = get(url);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      all.addAll(issuers(body));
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

  private void assertProblem(String pathAndQuery, String code) throws Exception {
    HttpResponse<byte[]> response = get(pathAndQuery);
    assertThat(response.statusCode()).as(pathAndQuery).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(t -> assertThat(t).startsWith("application/problem+json"));
    assertThat(json(response).path("code").asString()).as(pathAndQuery).isEqualTo(code);
  }

  // --- tests ---

  @Test
  void answersAnEmptyListWhenNoIssuerIsListed() throws Exception {
    HttpResponse<byte[]> response = get("/v1/issuers");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json(response)).isEqualTo(JSON.readTree("{\"items\":[]}"));
    assertThat(response.headers().firstValue("Link")).isEmpty();
  }

  @Test
  void listsEntriesWithEveryFieldAndNothingElseWithoutAToken() throws Exception {
    String issuer = "https://issuer.test/jwks";
    entry(issuer, T0, T1, 2);
    kid(issuer, "https://issuer.test/keys/1", T0, T0);
    kid(issuer, "https://issuer.test/keys/2", T1, T1);

    HttpResponse<byte[]> response = get("/v1/issuers");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json(response))
        .isEqualTo(
            JSON.readTree(
                """
                {"items":[{"issuer":"https://issuer.test/jwks",
                  "jwksUrl":"https://issuer.test/jwks",
                  "firstReportAt":"2026-11-02T09:15:00.123456Z",
                  "lastReportAt":"2026-12-06T12:00:00Z",
                  "reportCount":2,
                  "kids":[
                    {"kid":"https://issuer.test/keys/2","firstReportAt":"2026-12-06T12:00:00Z",
                     "lastReportAt":"2026-12-06T12:00:00Z"},
                    {"kid":"https://issuer.test/keys/1",
                     "firstReportAt":"2026-11-02T09:15:00.123456Z",
                     "lastReportAt":"2026-11-02T09:15:00.123456Z"}],
                  "kidsTruncated":false}]}
                """));
    String text = new String(response.body(), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
    for (String word : List.of("verified", "trusted", "valid", "fit", "sub", "label")) {
      assertThat(text).doesNotContain(word);
    }
  }

  @Test
  void listsAtMost100KeysAndSaysWhenThereAreMore() throws Exception {
    String issuer = "https://issuer.test/jwks";
    entry(issuer, T0, T1, 1);
    for (int i = 0; i < 101; i++) {
      Instant at = T0.plusSeconds(i);
      kid(issuer, "https://issuer.test/keys/" + i, at, at);
    }
    JsonNode item = json(get("/v1/issuers")).path("items").get(0);
    assertThat(item.path("kids").size()).isEqualTo(100);
    assertThat(item.path("kids").get(0).path("kid").asString())
        .isEqualTo("https://issuer.test/keys/100");
    assertThat(item.path("kidsTruncated").asBoolean()).isTrue();
  }

  @Test
  void pagesInByteOrderWithNextAndLink() throws Exception {
    String[] all = {
      "https://c.test/jwks",
      "https://a.test/jwks",
      "https://B.test/jwks",
      "http://z.test/jwks",
      "https://a.test/jwks/2",
      "urn:example:issuer"
    };
    listed(all);
    List<String> sorted = java.util.Arrays.stream(all).sorted().toList();

    assertThat(collect("/v1/issuers?limit=1")).containsExactlyElementsOf(sorted);
    assertThat(collect("/v1/issuers?limit=4")).containsExactlyElementsOf(sorted);
    JsonNode first = json(get("/v1/issuers?limit=2"));
    assertThat(first.path("next").asString()).startsWith("/v1/issuers?limit=2&cursor=");
    assertThat(issuers(json(get("/v1/issuers")))).containsExactlyElementsOf(sorted);
  }

  @Test
  void handsOutAbsoluteNextLinksWithAPublicBaseUrl() throws Exception {
    app.stop();
    start(PublicUrls.of("https://catalogue.example.org/ofc/"));
    listed("https://a.test/jwks", "https://b.test/jwks");
    JsonNode body = json(get("/v1/issuers?prefix=https%3A%2F%2F&limit=1"));
    assertThat(body.path("next").asString())
        .startsWith(
            "https://catalogue.example.org/ofc/v1/issuers?prefix=https%3A%2F%2F&limit=1&cursor=");
  }

  @Test
  void findsExactlyOneIssuerComparingTheDecodedValue() throws Exception {
    listed(
        "https://a.test/jwks",
        "https://a.test/jwks/2",
        "https://a.test/j%C3%A4",
        "https://a.test/a+b",
        "https://a.test/a%20b");

    assertThat(collect("/v1/issuers?issuer=https%3A%2F%2Fa.test%2Fjwks&limit=1"))
        .containsExactly("https://a.test/jwks");
    assertThat(collect("/v1/issuers?issuer=https://a.test/jwks"))
        .containsExactly("https://a.test/jwks");
    assertThat(collect("/v1/issuers?issuer=https%3A%2F%2Fa.test%2Fj%25C3%25A4"))
        .containsExactly("https://a.test/j%C3%A4");
    assertThat(collect("/v1/issuers?issuer=https://a.test/a+b"))
        .containsExactly("https://a.test/a+b");
    assertThat(collect("/v1/issuers?issuer=https://a.test/a%2520b"))
        .containsExactly("https://a.test/a%20b");
    assertThat(collect("/v1/issuers?issuer=https://a.test/unknown")).isEmpty();
  }

  @Test
  void findsEveryIssuerWithAPrefixInOrderAndPages() throws Exception {
    listed(
        "https://a.test/jwks",
        "https://a.test/jwks/2",
        "https://a.test/jwkt",
        "https://b.test/jwks",
        "http://a.test/jwks",
        "urn:example:issuer");

    assertThat(collect("/v1/issuers?prefix=https%3A%2F%2Fa.test%2Fjwks&limit=1"))
        .containsExactly("https://a.test/jwks", "https://a.test/jwks/2");
    assertThat(collect("/v1/issuers?prefix=https://&limit=1"))
        .containsExactly(
            "https://a.test/jwks",
            "https://a.test/jwks/2",
            "https://a.test/jwkt",
            "https://b.test/jwks");
    assertThat(collect("/v1/issuers?prefix=ftp")).isEmpty();
    assertThat(collect("/v1/issuers?prefix=%00")).isEmpty();
    assertThat(collect("/v1/issuers?prefix=%C3%A4")).isEmpty();
  }

  @Test
  void refusesInvalidOrCombinedFiltersLimitsAndCursors() throws Exception {
    listed("https://a.test/jwks", "https://b.test/jwks");
    String cursor = json(get("/v1/issuers?prefix=https://&limit=1")).path("next").asString();
    String prefixCursor = cursor.substring(cursor.indexOf("cursor=") + 7);
    String allCursor =
        json(get("/v1/issuers?limit=1")).path("next").asString().replaceFirst(".*cursor=", "");
    String tooLong = "https://a.test/" + "a".repeat(2034);

    assertProblem("/v1/issuers?issuer=https://a.test/jwks&prefix=https://", "CONFLICTING_FILTERS");
    assertProblem("/v1/issuers?prefix=&issuer=", "CONFLICTING_FILTERS");
    assertProblem("/v1/issuers?issuer=", "INVALID_ISSUER");
    assertProblem("/v1/issuers?issuer", "INVALID_ISSUER");
    assertProblem(
        "/v1/issuers?issuer=https://a.test/jwks&issuer=https://a.test/jwks", "INVALID_ISSUER");
    assertProblem("/v1/issuers?issuer=" + tooLong, "INVALID_ISSUER");
    assertProblem("/v1/issuers?issuer=a.test/jwks", "INVALID_ISSUER");
    assertProblem("/v1/issuers?issuer=https://a.test/%C3%A4", "INVALID_ISSUER");
    assertProblem("/v1/issuers?prefix=", "INVALID_PREFIX");
    assertProblem("/v1/issuers?prefix=a&prefix=b", "INVALID_PREFIX");
    assertProblem("/v1/issuers?prefix=" + "a".repeat(2049), "INVALID_PREFIX");
    assertProblem("/v1/issuers?prefix=%E0", "INVALID_PREFIX");
    assertProblem("/v1/issuers?limit=0", "INVALID_LIMIT");
    assertProblem("/v1/issuers?limit=1001", "INVALID_LIMIT");
    assertProblem("/v1/issuers?limit=abc", "INVALID_LIMIT");
    assertProblem("/v1/issuers?limit=1&limit=2", "INVALID_LIMIT");
    assertProblem("/v1/issuers?cursor=", "INVALID_CURSOR");
    assertProblem("/v1/issuers?cursor=%25%25%25", "INVALID_CURSOR");
    assertProblem("/v1/issuers?cursor=bm90LWEtY3Vyc29y", "INVALID_CURSOR");
    assertProblem("/v1/issuers?cursor=" + prefixCursor, "INVALID_CURSOR");
    assertProblem("/v1/issuers?prefix=https://a&cursor=" + prefixCursor, "INVALID_CURSOR");
    assertProblem("/v1/issuers?issuer=https://a.test/jwks&cursor=" + allCursor, "INVALID_CURSOR");
    assertProblem("/v1/issuers?cursor=" + allCursor + "&cursor=" + allCursor, "INVALID_CURSOR");
    // The valid ones
    assertThat(get("/v1/issuers?limit=1000").statusCode()).isEqualTo(200);
    assertThat(get("/v1/issuers?prefix=" + "a".repeat(2048)).statusCode()).isEqualTo(200);
    assertThat(get("/v1/issuers?cursor=" + allCursor).statusCode()).isEqualTo(200);
  }

  @Test
  void documentsTheDirectoryAndThatListingImpliesNoTrust() {
    JsonNode document = JSON.readTree(OpenApiDocument.load().json());
    JsonNode operation = document.path("paths").path("/v1/issuers").path("get");
    assertThat(operation.path("security").isMissingNode()).isTrue();
    assertThat(operation.path("description").asString())
        .contains("findability")
        .contains("implies no trust");
    Set<String> parameters = new java.util.HashSet<>();
    operation.path("parameters").forEach(p -> parameters.add(p.path("name").asString()));
    assertThat(parameters).containsExactlyInAnyOrder("issuer", "prefix", "limit", "cursor");
    assertThat(
            document
                .path("components")
                .path("schemas")
                .path("IssuerEntry")
                .path("required")
                .toString())
        .contains("jwksUrl")
        .contains("kidsTruncated");
  }
}
