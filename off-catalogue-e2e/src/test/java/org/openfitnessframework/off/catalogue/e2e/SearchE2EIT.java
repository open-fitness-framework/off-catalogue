package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-8 AC-21 (and AC-5 to AC-8, AC-11, AC-14, AC-16, AC-18, AC-19, AC-22): the searches against
 * the built image. Reports of two snapshots are ingested as in PROJ-7's E2E tests (issuer keys
 * generated now, JWKS served over HTTPS with the test CA), one of them with failed outcomes only; a
 * profile is published as in PROJ-6's. Every response is checked against the OpenAPI document. All
 * ids of this run are unique, so other tests' data never shows up in the results.
 */
class SearchE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-search-publisher-" + RUN;
  private static final String BASE = "https://e2e.example/" + RUN;
  private static final String CHECK = BASE + "/definitions/check";
  private static final String OTHER = BASE + "/definitions/other";
  private static final String PROFILE = BASE + "/profiles/ova";
  private static final String PURPOSE = BASE + "/purposes/ova";
  private static final String ASSET = BASE + "/assets/buildings";

  private static String issuer = "";
  private static TestReports.@Nullable IssuerKey key;
  private static String checkDigest = "";
  private static String otherDigest = "";
  private static String profileDigest = "";
  private static String positive = "";
  private static String negative = "";
  private static String elsewhere = "";
  private static final SearchFixtures.Subject S1 = SearchFixtures.Subject.of(ASSET, "s1");
  private static final SearchFixtures.Subject S2 = SearchFixtures.Subject.of(ASSET, "s2");

  @BeforeAll
  static void seed() throws Exception {
    TestIssuer server = TestIssuer.get();
    String path = "/issuers/" + RUN + "/search/jwks";
    issuer = server.uri(path);
    key = TestReports.generate(issuer + "/key-1");
    server.serveJwks(path, TestReports.jwksOf(key));

    String check = definition(CHECK, "1");
    String other = definition(OTHER, "1");
    checkDigest = digest(check);
    otherDigest = digest(other);
    assertStatus(publish("/v1/definitions", bytes(check), "application/json"), 201);
    assertStatus(publish("/v1/definitions", bytes(other), "application/json"), 201);
    String document =
        profile(
            PROFILE,
            "1",
            PURPOSE,
            List.of(
                requirement("conformity", CHECK, checkDigest, "{\"schema\":\"v2\"}"),
                requirement("completeness", OTHER, otherDigest, "{}")));
    assertStatus(publish("/v1/profiles", bytes(document), "application/json"), 201);
    profileDigest = digest(document);

    positive =
        report(
            "r1",
            S1,
            record("a", CHECK, checkDigest, "{\"schema\":\"v2\"}", "earl:passed"),
            record("b", OTHER, otherDigest, "{}", "earl:passed"));
    // Only failed outcomes: listed like any other report
    negative =
        report("r2", S1, record("a", CHECK, checkDigest, "{ \"schema\" : \"v2\" }", "earl:failed"));
    elsewhere = report("r3", S2, record("a", OTHER, otherDigest, "{}", "earl:passed"));
    // About S1, but no record for a requirement of the profile
    report("r4", S1, record("a", CHECK, checkDigest, "{\"schema\":\"v1\"}", "earl:passed"));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static HttpResponse<byte[]> publish(String path, byte[] body, String type)
      throws Exception {
    return Api.post(
        path,
        HttpRequest.BodyPublishers.ofByteArray(body),
        "Authorization",
        "Bearer " + UploadE2EIT.token(PUBLISHER, true),
        "Content-Type",
        type);
  }

  /** Ingests a report as in PROJ-7's E2E tests; the next search must find it (AC-18). */
  private static String report(String name, SearchFixtures.Subject subject, String... records)
      throws Exception {
    TestReports.IssuerKey signing = java.util.Objects.requireNonNull(key);
    byte[] jws =
        TestReports.sign(
            signing, payload(issuer, BASE + "/reports/" + name, subject, List.of(records)));
    HttpResponse<byte[]> response = publish("/v1/reports", jws, "application/vc+jwt");
    assertStatus(response, 201);
    String hex = Sha256.of(jws).hex();
    JsonNode found = json(Api.get("/v1/reports?issuer=" + enc(issuer)));
    assertThat(digests(found)).contains(hex);
    return hex;
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertStatus(HttpResponse<byte[]> response, int status) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
  }

  private static List<String> digests(JsonNode body) {
    List<String> digests = new ArrayList<>();
    body.path("items").forEach(item -> digests.add(item.path("digest").path("value").asString()));
    return digests;
  }

  private static JsonNode ok(String pathAndQuery) throws Exception {
    HttpResponse<byte[]> response = Api.get(pathAndQuery);
    assertStatus(response, 200);
    noTrustWording(response);
    return json(response);
  }

  private static void noTrustWording(HttpResponse<byte[]> response) {
    String text =
        new String(response.body(), StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
    for (String word :
        List.of("verified", "trusted", "trustworthy", "\"valid\"", "\"sub\"", PUBLISHER)) {
      assertThat(text).doesNotContain(word);
    }
  }

  @Test
  void findsTheReportsAboutASnapshotForAProfileWithTheNegativeOneAndTheRightMatches()
      throws Exception {
    JsonNode body =
        ok(
            "/v1/reports?profile="
                + enc(PROFILE)
                + "&profileDigest="
                + profileDigest
                + "&snapshotId="
                + enc(S1.snapshotId()));
    assertThat(digests(body)).containsExactly(negative, positive);
    JsonNode negativeItem = body.path("items").get(0);
    assertThat(negativeItem.path("matches").toString()).isEqualTo("[\"conformity\"]");
    assertThat(negativeItem.path("subject").path("snapshotId").asString())
        .isEqualTo(S1.snapshotId());
    assertThat(negativeItem.path("issuer").asString()).isEqualTo(issuer);
    assertThat(negativeItem.toString()).doesNotContain("earl:").doesNotContain("outcome");
    assertThat(body.path("items").get(1).path("matches").toString())
        .isEqualTo("[\"conformity\",\"completeness\"]");
    // The bytes behind href are the stored report
    String href = negativeItem.path("href").asString();
    assertThat(href).endsWith("/artifacts/sha256/" + negative);
  }

  @Test
  void findsReportsByBindingDefinitionParametersAndIssuer() throws Exception {
    assertThat(digests(ok("/v1/reports?snapshotId=" + enc(S2.snapshotId()))))
        .containsExactly(elsewhere);
    assertThat(digests(ok("/v1/reports?digest=" + S1.digest() + "&digestKind=content")))
        .contains(negative, positive)
        .doesNotContain(elsewhere);
    assertThat(digests(ok("/v1/reports?definition=" + enc(OTHER))))
        .containsExactly(elsewhere, positive);
    assertThat(
            digests(
                ok(
                    "/v1/reports?definition="
                        + enc(CHECK)
                        + "&definitionDigest="
                        + checkDigest
                        + "&parameters="
                        + enc("{\"schema\":\"v2\"}"))))
        .containsExactly(negative, positive);
    assertThat(digests(ok("/v1/reports?issuer=" + enc(issuer) + "&assetId=" + enc(ASSET))))
        .hasSize(4);
    HttpResponse<byte[]> missing =
        Api.get(
            "/v1/reports?profile=" + enc(PROFILE + "/none") + "&profileDigest=" + profileDigest);
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(json(missing).path("code").asString()).isEqualTo("PROFILE_NOT_FOUND");
    HttpResponse<byte[]> invalid = Api.get("/v1/reports?digestKind=content");
    assertThat(invalid.statusCode()).isEqualTo(400);
  }

  @Test
  void searchesByStatementsWithoutAToken() throws Exception {
    String body =
        "{\"statements\":[{\"definition\":{\"id\":\""
            + OTHER
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + otherDigest
            + "\"}},\"parameters\":{}}],\"assetId\":\""
            + ASSET
            + "\"}";
    HttpResponse<byte[]> response =
        Api.post(
            "/v1/reports/search",
            HttpRequest.BodyPublishers.ofByteArray(bytes(body)),
            "Content-Type",
            "application/json");
    assertStatus(response, 200);
    noTrustWording(response);
    JsonNode page = json(response);
    assertThat(digests(page)).containsExactly(elsewhere, positive);
    assertThat(page.path("items").get(0).path("matches").toString()).isEqualTo("[0]");
    HttpResponse<byte[]> notJson =
        Api.post(
            "/v1/reports/search",
            HttpRequest.BodyPublishers.ofByteArray(bytes("[]")),
            "Content-Type",
            "application/json");
    assertThat(notJson.statusCode()).isEqualTo(400);
    assertThat(json(notJson).path("code").asString()).isEqualTo("INVALID_SEARCH");
  }

  @Test
  void findsProfilesByPurposeAndDefinition() throws Exception {
    JsonNode byPurpose = ok("/v1/profiles?purpose=" + enc(PURPOSE));
    assertThat(digests(byPurpose)).containsExactly(profileDigest);
    JsonNode item = byPurpose.path("items").get(0);
    assertThat(item.path("id").asString()).isEqualTo(PROFILE);
    assertThat(item.path("purpose").path("id").asString()).isEqualTo(PURPOSE);
    assertThat(item.path("definitions").size()).isEqualTo(2);
    assertThat(
            digests(
                ok("/v1/profiles?definition=" + enc(CHECK) + "&definitionDigest=" + checkDigest)))
        .containsExactly(profileDigest);
  }

  @Test
  void pagesWithLimitOne() throws Exception {
    List<String> seen = new ArrayList<>();
    @Nullable String url = "/v1/reports?limit=1&assetId=" + enc(ASSET);
    int pages = 0;
    while (url != null && pages++ < 10) {
      HttpResponse<byte[]> response = Api.get(url);
      assertStatus(response, 200);
      JsonNode body = json(response);
      seen.addAll(digests(body));
      @Nullable String next = body.has("next") ? body.path("next").asString() : null;
      if (next == null) {
        assertThat(response.headers().firstValue("Link")).isEmpty();
        url = null;
      } else {
        assertThat(response.headers().firstValue("Link")).hasValue("<" + next + ">; rel=\"next\"");
        // next is absolute with OFC_PUBLIC_BASE_URL; follow it relative to the test's base URL
        int path = next.indexOf("/v1/");
        url = next.substring(path);
      }
    }
    assertThat(seen).hasSize(4).doesNotHaveDuplicates().contains(positive, negative, elsewhere);
  }
}
