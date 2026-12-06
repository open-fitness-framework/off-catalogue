package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-9 AC-14 (and AC-2 to AC-4, AC-7 to AC-12, AC-15): GET /v1/issuers against the built image.
 * Two test issuers of this run (as in PROJ-7's E2E tests) publish reports: issuer one with two keys
 * and a re-signed report, issuer two with one key. Every response is checked against the OpenAPI
 * document. Other tests share the catalogue, so every list is narrowed to this run's issuers with
 * {@code prefix}.
 */
class IssuersE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-issuer-directory-" + RUN;

  private static String base = "";
  private static String one = "";
  private static String two = "";
  private static TestReports.IssuerKey oneKey1 = TestReports.generate("https://unused/1");
  private static TestReports.IssuerKey oneKey2 = TestReports.generate("https://unused/2");
  private static TestReports.IssuerKey twoKey = TestReports.generate("https://unused/3");

  private static String token() {
    Map<String, Object> claims =
        TestGateway.claims(
            TestEnvironment.gatewayIssuer(), TestEnvironment.gatewayAudience(), PUBLISHER);
    claims.put("roles", List.of("ofc:publish"));
    return TestEnvironment.gateway().es256(claims);
  }

  private static void publish(byte[] jws) throws Exception {
    HttpResponse<byte[]> response =
        Api.post(
            "/v1/reports",
            HttpRequest.BodyPublishers.ofByteArray(jws),
            "Authorization",
            "Bearer " + token(),
            "Content-Type",
            "application/vc+jwt");
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(201);
  }

  /** Percent-encodes a query value: everything except RFC 3986 unreserved characters. */
  private static String encode(String value) {
    StringBuilder out = new StringBuilder();
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xff;
      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || c == '-'
          || c == '.'
          || c == '_'
          || c == '~') {
        out.append((char) c);
      } else {
        out.append('%').append(String.format(Locale.ROOT, "%02X", c));
      }
    }
    return out.toString();
  }

  private static String id(String name) {
    return "https://reports.example/" + RUN + "/issuers/" + name;
  }

  @BeforeAll
  static void publishReports() throws Exception {
    TestIssuer server = TestIssuer.get();
    String pathOne = "/issuers/" + RUN + "/directory/one/jwks";
    String pathTwo = "/issuers/" + RUN + "/directory/two/jwks";
    one = server.uri(pathOne);
    two = server.uri(pathTwo);
    base = server.uri("/issuers/" + RUN + "/directory/");
    oneKey1 = TestReports.generate(one + "/key-1");
    oneKey2 = TestReports.generate(one + "/key-2");
    twoKey = TestReports.generate(two + "/key-1");
    server.serveJwks(pathOne, TestReports.jwksOf(oneKey1, oneKey2));
    server.serveJwks(pathTwo, TestReports.jwksOf(twoKey));

    // Issuer one: report 1, the same payload re-signed, report 2 with its second key
    byte[] payload = TestReports.payload(one, id("one-1"), 1);
    publish(TestReports.sign(oneKey1, payload));
    publish(TestReports.sign(oneKey1, payload));
    publish(TestReports.sign(oneKey2, TestReports.payload(one, id("one-2"), 1)));
    // Issuer two: one report
    publish(TestReports.sign(twoKey, TestReports.payload(two, id("two-1"), 1)));
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static JsonNode ok(String pathAndQuery) throws Exception {
    HttpResponse<byte[]> response = Api.get(pathAndQuery);
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(200);
    return json(response);
  }

  /** The path and query of a next URL (absolute when the OFC has a public base URL). */
  private static String pathAndQuery(String next) {
    if (next.startsWith("/")) {
      return next;
    }
    URI uri = URI.create(next);
    String path = uri.getRawPath();
    int api = path.indexOf("/v1/issuers");
    return path.substring(api) + "?" + uri.getRawQuery();
  }

  private static List<JsonNode> collect(String first, List<Integer> pageSizes) throws Exception {
    List<JsonNode> items = new ArrayList<>();
    @Nullable String url = first;
    int pages = 0;
    while (url != null && pages++ < 20) {
      HttpResponse<byte[]> response = Api.get(url);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      body.path("items").forEach(items::add);
      pageSizes.add(body.path("items").size());
      if (body.has("next")) {
        String next = body.path("next").asString();
        assertThat(response.headers().firstValue("Link")).hasValue("<" + next + ">; rel=\"next\"");
        url = pathAndQuery(next);
      } else {
        assertThat(response.headers().firstValue("Link")).isEmpty();
        url = null;
      }
    }
    return items;
  }

  private static JsonNode only(String issuer) throws Exception {
    JsonNode items = ok("/v1/issuers?issuer=" + encode(issuer)).path("items");
    assertThat(items.size()).isEqualTo(1);
    return items.get(0);
  }

  @Test
  void listsBothIssuersWithTheirCountsAndKeys() throws Exception {
    JsonNode first = only(one);
    assertThat(first.path("issuer").asString()).isEqualTo(one);
    assertThat(first.path("jwksUrl").asString()).isEqualTo(one);
    // The re-signed report does not count again
    assertThat(first.path("reportCount").asLong()).isEqualTo(2);
    assertThat(first.path("kidsTruncated").asBoolean()).isFalse();
    JsonNode kids = first.path("kids");
    assertThat(kids.size()).isEqualTo(2);
    // The second key was used last
    assertThat(kids.get(0).path("kid").asString()).isEqualTo(oneKey2.kid());
    assertThat(kids.get(1).path("kid").asString()).isEqualTo(oneKey1.kid());
    Instant firstAt = Instant.parse(first.path("firstReportAt").asString());
    Instant lastAt = Instant.parse(first.path("lastReportAt").asString());
    assertThat(firstAt).isBefore(lastAt);
    assertThat(Instant.parse(kids.get(1).path("firstReportAt").asString())).isEqualTo(firstAt);
    assertThat(Instant.parse(kids.get(1).path("lastReportAt").asString()))
        .isAfter(firstAt)
        .isBeforeOrEqualTo(lastAt);
    assertThat(Instant.parse(kids.get(0).path("lastReportAt").asString())).isEqualTo(lastAt);

    JsonNode second = only(two);
    assertThat(second.path("reportCount").asLong()).isEqualTo(1);
    assertThat(second.path("kids").size()).isEqualTo(1);
    assertThat(second.path("kids").get(0).path("kid").asString()).isEqualTo(twoKey.kid());
    assertThat(second.path("firstReportAt").asString())
        .isEqualTo(second.path("lastReportAt").asString());

    // No validity or trust wording, no publisher sub or label
    for (JsonNode entry : List.of(first, second)) {
      assertThat(entry.propertyNames())
          .containsExactlyInAnyOrder(
              "issuer",
              "jwksUrl",
              "firstReportAt",
              "lastReportAt",
              "reportCount",
              "kids",
              "kidsTruncated");
      String text = entry.toString().toLowerCase(Locale.ROOT);
      assertThat(text)
          .doesNotContain("verified", "trusted", "valid", PUBLISHER.toLowerCase(Locale.ROOT));
    }
  }

  @Test
  void findsTheIssuersOfThisRunByPrefixAndPagesWithLimit1() throws Exception {
    List<Integer> sizes = new ArrayList<>();
    List<JsonNode> items = collect("/v1/issuers?prefix=" + encode(base) + "&limit=1", sizes);
    assertThat(items).extracting(i -> i.path("issuer").asString()).containsExactly(one, two);
    assertThat(sizes).containsExactly(1, 1);

    assertThat(ok("/v1/issuers?prefix=" + encode(one)).path("items").size()).isEqualTo(1);
    assertThat(ok("/v1/issuers?prefix=" + encode(base + "none/")).path("items").size()).isZero();
    assertThat(ok("/v1/issuers?issuer=" + encode(base + "unknown/jwks")).path("items").size())
        .isZero();
  }

  @Test
  void pagesTheWholeDirectoryInByteOrder() throws Exception {
    List<Integer> sizes = new ArrayList<>();
    List<JsonNode> items = collect("/v1/issuers?limit=1000", sizes);
    List<String> issuers = items.stream().map(i -> i.path("issuer").asString()).toList();
    assertThat(issuers).contains(one, two);
    List<String> sorted =
        issuers.stream()
            .sorted((a, b) ->
                java.util.Arrays.compareUnsigned(
                    a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)))
            .toList();
    assertThat(issuers).containsExactlyElementsOf(sorted).doesNotHaveDuplicates();
  }

  @Test
  void refusesInvalidFiltersWithAProblemCode() throws Exception {
    Map<String, String> cases =
        Map.of(
            "/v1/issuers?issuer=" + encode(one) + "&prefix=https",
            "CONFLICTING_FILTERS",
            "/v1/issuers?issuer=",
            "INVALID_ISSUER",
            "/v1/issuers?issuer=not-a-uri",
            "INVALID_ISSUER",
            "/v1/issuers?prefix=",
            "INVALID_PREFIX",
            "/v1/issuers?limit=0",
            "INVALID_LIMIT",
            "/v1/issuers?limit=1001",
            "INVALID_LIMIT",
            "/v1/issuers?cursor=bm90LWEtY3Vyc29y",
            "INVALID_CURSOR");
    for (Map.Entry<String, String> c : cases.entrySet()) {
      HttpResponse<byte[]> response = Api.get(c.getKey());
      assertThat(response.statusCode()).as(c.getKey()).isEqualTo(400);
      assertThat(json(response).path("code").asString()).as(c.getKey()).isEqualTo(c.getValue());
    }
    // A cursor of the prefix list is refused for the whole list
    String next = ok("/v1/issuers?prefix=" + encode(base) + "&limit=1").path("next").asString();
    String cursor = next.substring(next.indexOf("cursor=") + "cursor=".length());
    HttpResponse<byte[]> foreign = Api.get("/v1/issuers?cursor=" + cursor);
    assertThat(foreign.statusCode()).isEqualTo(400);
    assertThat(json(foreign).path("code").asString()).isEqualTo("INVALID_CURSOR");
  }
}
