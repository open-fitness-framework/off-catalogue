package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.util.Models;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-15 AC-22 against the built image: every page type with stored profiles, definitions,
 * reports, an issuer and an evidence object, a withdrawn and a deleted digest, an empty list, a
 * second page with a small limit, a refused filter and an unknown digest, checked for AC-3 to
 * AC-11; and {@code /dcat} in both formats. The page URLs are written to {@code
 * target/pages-urls.txt} for the accessibility and HTML check of {@code scripts/pages} (AC-6). All
 * ids of this run are unique.
 */
class PagesE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-pages-publisher-" + RUN;
  private static final String BASE = "https://e2e.example/" + RUN + "/pages";
  private static final String CHECK = BASE + "/definitions/check";
  private static final String MARKUP = BASE + "/definitions/markup";
  private static final String PROFILE = BASE + "/profiles/p";
  private static final String PURPOSE = BASE + "/purposes/p";
  private static final String ASSET = BASE + "/assets/a";
  private static final String SCRIPT = "<script>alert(1)</script>";

  /** The digest the fixture payloads pin for the method (never stored). */
  private static final String UNHELD =
      "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d";

  private static final Pattern HANDLER =
      Pattern.compile("<[^>]*\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
  private static final Pattern ASSET_REF =
      Pattern.compile("<(?:link|img)[^>]*\\s(?:href|src)=\"([^\"]*)\"");
  private static final Pattern WORDS =
      Pattern.compile("\\b(verified|valid|trusted|fit)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern NEXT = Pattern.compile("href=\"([^\"]+)\" rel=\"next\"");

  private static String issuer = "";
  private static String check1 = "";
  private static String check2 = "";
  private static String markup = "";
  private static String profileDigest = "";
  private static String evidence = "";
  private static String report = "";
  private static @Nullable String deleted;
  private static final Set<String> VISITED = new LinkedHashSet<>();

  @BeforeAll
  static void seed() throws Exception {
    TestIssuer server = TestIssuer.get();
    String path = "/issuers/" + RUN + "/pages/jwks";
    issuer = server.uri(path);
    TestReports.IssuerKey key = TestReports.generate(issuer + "/key-1");
    server.serveJwks(path, TestReports.jwksOf(key));

    String first = definition(CHECK, "1");
    String second = definition(CHECK, "2");
    String withMarkup =
        definition(MARKUP, "1")
            .replace("\"name\":\"Check 1\"", "\"name\":\"Markup <script>alert(1)</script>\"");
    check1 = digest(first);
    check2 = digest(second);
    markup = digest(withMarkup);
    for (String document : List.of(first, second, withMarkup)) {
      assertStatus(publish("/v1/definitions", bytes(document), "application/json"), 201);
    }
    String profileDocument =
        profile(
            PROFILE,
            "1",
            PURPOSE,
            List.of(requirement("dataset", CHECK, check1, "{\"dataset\":\"x\"}")));
    profileDigest = digest(profileDocument);
    assertStatus(publish("/v1/profiles", bytes(profileDocument), "application/json"), 201);

    HttpResponse<byte[]> uploaded =
        UploadE2EIT.upload(
            PUBLISHER, "evidence", null, bytes("{\"log\":\"" + RUN + "\"}"), "application/json");
    assertStatus(uploaded, 201);
    evidence = Sha256.of(bytes("{\"log\":\"" + RUN + "\"}")).hex();

    String payload =
        new String(
                payload(
                    issuer,
                    BASE + "/reports/1",
                    SearchFixtures.Subject.of(ASSET, "s1"),
                    List.of(record("a", CHECK, check1, "{\"dataset\":\"x\"}", "earl:passed"))),
                StandardCharsets.UTF_8)
            .replace(
                "\"resource\":{\"id\":\"https://validator.example/runs/8812/log.json\","
                    + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + UNHELD,
                "\"resource\":{\"id\":\"https://validator.example/runs/8812/log.json\","
                    + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + evidence);
    byte[] jws = TestReports.sign(key, bytes(payload));
    assertStatus(publish("/v1/reports", jws, "application/vc+jwt"), 201);
    report = Sha256.of(jws).hex();

    // withdrawn: the second version of the check
    assertStatus(
        Api.send(
            "PUT",
            "/v1/artifacts/sha256/" + check2 + "/withdrawal",
            "Authorization",
            "Bearer " + UploadE2EIT.token(PUBLISHER, true)),
        200);
    // deleted: a second evidence object, removed by the operator command in the OFC container
    if (TestEnvironment.composeEnvironment()) {
      byte[] doomed = bytes("{\"personal\":\"" + RUN + "\"}");
      assertStatus(
          UploadE2EIT.upload(PUBLISHER, "evidence", null, doomed, "application/json"), 201);
      String hex = Sha256.of(doomed).hex();
      Docker.Result result =
          Docker.exec(
              Docker.container("ofc"),
              "ofc",
              "artifact",
              "delete",
              "--digest",
              hex,
              "--reason",
              "personal-data");
      assertThat(result.exitCode()).as(result.output()).isZero();
      deleted = hex;
    }
  }

  /** AC-6: the visited pages, for scripts/pages/check.mjs. */
  @AfterAll
  static void writeUrls() throws Exception {
    Path target = Path.of("target");
    Files.createDirectories(target);
    Files.write(target.resolve("pages-urls.txt"), VISITED, StandardCharsets.UTF_8);
  }

  // --- helpers ---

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

  private static void assertStatus(HttpResponse<byte[]> response, int status) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
  }

  /** A page, without following redirects and without the API contract. */
  private static HttpResponse<String> raw(String pathAndQuery, String... headers) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + pathAndQuery))
            .timeout(Duration.ofSeconds(30))
            .GET();
    if (headers.length > 0) {
      request.headers(headers);
    }
    return Api.CLIENT.send(
        request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  /** A page with the checks of AC-3, AC-4, AC-10 and AC-11. */
  private static String page(String pathAndQuery, int status) throws Exception {
    HttpResponse<String> response = raw(pathAndQuery);
    String html = response.body();
    assertThat(response.statusCode()).as(pathAndQuery).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type").orElse(""))
        .as(pathAndQuery)
        .startsWith("text/html");
    assertThat(response.headers().firstValue("Content-Security-Policy"))
        .as(pathAndQuery)
        .hasValue("default-src 'self'; frame-ancestors 'none'");
    assertThat(response.headers().firstValue("X-Content-Type-Options"))
        .as(pathAndQuery)
        .hasValue("nosniff");
    assertThat(response.headers().firstValue("Set-Cookie")).as(pathAndQuery).isEmpty();
    assertThat(html.toLowerCase(Locale.ROOT)).as(pathAndQuery).doesNotContain("<script");
    assertThat(HANDLER.matcher(html).find()).as("handler on %s", pathAndQuery).isFalse();
    Matcher refs = ASSET_REF.matcher(html);
    while (refs.find()) {
      assertThat(URI.create(refs.group(1)).getPath()).as(pathAndQuery).startsWith("/static/");
    }
    assertThat(html)
        .as(pathAndQuery)
        .contains("<span>OFF Catalogue</span>")
        .contains("This catalogue makes no claims about validity, trust or fitness.")
        .contains("/openapi.json\"", "/dcat\"")
        // operator details of the test environment (compose.test.yml)
        .contains("OFC test environment", "mailto:contact@operator.test")
        .contains("https://operator.test/legal", "https://operator.test/privacy");
    assertThat(WORDS.matcher(html.replaceAll("<[^>]*>", " ")).find())
        .as("wording on %s", pathAndQuery)
        .isFalse();
    assertThat(html).as(pathAndQuery).doesNotContain(PUBLISHER);
    VISITED.add(pathAndQuery);
    return html;
  }

  private static void redirect(String from, String to) throws Exception {
    HttpResponse<String> response = raw(from);
    assertThat(response.statusCode()).as(from).isEqualTo(303);
    assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath())
        .as(from)
        .isEqualTo(to);
  }

  // --- pages ---

  @Test
  void everyPageType() throws Exception {
    assertThat(page("/", 200)).contains("action=\"").contains("name=\"snapshotId\"");
    assertThat(page("/profiles?purpose=" + enc(PURPOSE), 200)).contains(profileDigest);
    assertThat(page("/profiles/" + profileDigest, 200))
        .contains(PROFILE, "Reports for a snapshot", "/definitions/" + check1);
    assertThat(page("/definitions?prefix=" + enc(BASE), 200))
        .contains(check1, markup)
        .doesNotContain(check2);
    assertThat(page("/definitions/" + check1, 200)).contains(CHECK, "/profiles/" + profileDigest);
    assertThat(page("/issuers?prefix=" + enc(issuer), 200)).contains(issuer);
    assertThat(page("/issuers/entry?issuer=" + enc(issuer), 200))
        .contains(issuer + "/key-1", "implies no trust");
    assertThat(page("/reports?issuer=" + enc(issuer), 200)).contains(report, "candidates");
    String detail = page("/reports/" + report, 200);
    assertThat(detail)
        .contains("/digests/" + evidence + "\"")
        .contains(UNHELD)
        .doesNotContain("/digests/" + UNHELD + "\"")
        .contains("Readable view, the artifact is the stored bytes.");
    assertThat(page("/digests/" + evidence, 200)).contains(">evidence<", "application/json");
    assertThat(
            page(
                "/reports?snapshotId="
                    + enc(ASSET + "/snapshots/s1")
                    + "&profile="
                    + enc(PROFILE)
                    + "&profileDigest="
                    + profileDigest,
                200))
        .contains(report);
  }

  @Test
  void escapedMarkupAndRedirects() throws Exception {
    assertThat(page("/definitions/" + markup, 200))
        .doesNotContain(SCRIPT)
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;");
    redirect("/profiles/" + check1, "/definitions/" + check1);
    redirect("/digests/" + report, "/reports/" + report);
    redirect("/reports/" + evidence, "/digests/" + evidence);
  }

  @Test
  void withdrawnDeletedUnknownAndRefused() throws Exception {
    String withdrawn = page("/definitions/" + check2, 200);
    assertThat(withdrawn).contains(">withdrawn<", "withdrawnAt");
    assertThat(page("/definitions?withdrawn=include&prefix=" + enc(CHECK), 200))
        .contains(check2, ">withdrawn<");
    assertThat(page("/reports/" + "0".repeat(64), 404)).contains("ARTIFACT_NOT_FOUND");
    assertThat(page("/definitions?kind=other", 400)).contains("INVALID_FILTER");
    assertThat(page("/issuers/entry", 400)).contains("MISSING_PARAMETER");
    String hex = deleted;
    assumeTrue(hex != null, "needs the containers of compose.test.yml");
    assertThat(page("/digests/" + Objects.requireNonNull(hex), 410))
        .contains("ARTIFACT_DELETED", "deletedAt", "personal-data");
  }

  @Test
  void emptyListsAndASecondPage() throws Exception {
    assertThat(page("/reports?snapshotId=" + enc(BASE + "/nothing"), 200))
        .contains("No report matches these filters.")
        .doesNotContain("<table");
    String first = page("/definitions?prefix=" + enc(BASE) + "&limit=1", 200);
    Matcher next = NEXT.matcher(first);
    assertThat(next.find()).isTrue();
    URI url = URI.create(next.group(1).replace("&amp;", "&"));
    String second = page(url.getRawPath() + "?" + url.getRawQuery(), 200);
    assertThat(second).contains("/definitions/");
    List<String> both = new ArrayList<>();
    for (String html : List.of(first, second)) {
      Matcher rows = Pattern.compile("href=\"[^\"]*/definitions/([0-9a-f]{64})\"").matcher(html);
      while (rows.find()) {
        both.add(rows.group(1));
      }
    }
    assertThat(both).containsExactly(check1, markup);
  }

  @Test
  void definitionsApi() throws Exception {
    HttpResponse<byte[]> response = Api.get("/v1/definitions?prefix=" + enc(BASE));
    assertStatus(response, 200);
    JsonNode body = JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
    List<String> ids = new ArrayList<>();
    body.path("items").forEach(item -> ids.add(item.path("digest").path("value").asString()));
    assertThat(ids).containsExactly(check1, markup);
  }

  @Test
  void dcatInBothFormats() throws Exception {
    HttpResponse<String> jsonLd = raw("/dcat");
    assertThat(jsonLd.statusCode()).isEqualTo(200);
    assertThat(jsonLd.headers().firstValue("Content-Type").orElse(""))
        .startsWith("application/ld+json");
    HttpResponse<String> turtle = raw("/dcat", "Accept", "text/turtle");
    assertThat(turtle.headers().firstValue("Content-Type").orElse("")).startsWith("text/turtle");
    String base = TestEnvironment.baseUrl() + "/dcat";
    Model a =
        Rio.parse(
            new ByteArrayInputStream(jsonLd.body().getBytes(StandardCharsets.UTF_8)),
            base,
            RDFFormat.JSONLD);
    Model b =
        Rio.parse(
            new ByteArrayInputStream(turtle.body().getBytes(StandardCharsets.UTF_8)),
            base,
            RDFFormat.TURTLE);
    assertThat(Models.isomorphic(a, b)).isTrue();
    assertThat(jsonLd.body()).contains("dcat:Catalog", "dcat:DataService", "OFC test environment");
    assertThat(raw("/dcat", "Accept", "text/html").headers().firstValue("Content-Type").orElse(""))
        .startsWith("application/ld+json");
  }
}
