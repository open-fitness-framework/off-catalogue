package org.openfitnessframework.off.catalogue.server.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.ASSET;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.CHECK;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.IMG;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.ISSUER;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.LABELLED;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.ODD_ISSUER;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.PROFILE;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.SCRIPT;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.UNHELD;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.UNLABELLED;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.server.PublicUrls;

/**
 * The read-only pages in the process (PROJ-15 AC-3 to AC-18, EC-1 to EC-3, EC-5 to EC-7, EC-10),
 * against a catalogue with fixed content ({@link PageCatalogue}).
 */
class PagesTest {

  private static final Pattern HANDLER =
      Pattern.compile("<[^>]*\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
  private static final Pattern ASSET_REF =
      Pattern.compile("<(?:link|img)[^>]*\\s(?:href|src)=\"([^\"]*)\"");
  private static final Pattern WORDS =
      Pattern.compile("\\b(verified|valid|trusted|fit)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern TAG = Pattern.compile("<[^>]*>");

  private static PageCatalogue catalogue;

  @BeforeAll
  static void start() throws Exception {
    catalogue = new PageCatalogue(OperatorSettings.none(), null);
  }

  @AfterAll
  static void stop() throws Exception {
    catalogue.close();
  }

  private static String enc(String value) {
    return PublicUrls.encode(value);
  }

  /** Every page type with content, plus the error pages. */
  private static List<String> allPages() {
    PageCatalogue c = catalogue;
    return List.of(
        "/",
        "/profiles",
        "/profiles/" + c.profile,
        "/definitions",
        "/definitions?withdrawn=include",
        "/definitions/" + c.check1,
        "/definitions/" + c.check2,
        "/definitions/" + c.markup,
        "/issuers",
        "/issuers/entry?issuer=" + enc(ISSUER),
        "/issuers/entry?issuer=" + enc(ODD_ISSUER),
        "/reports",
        "/reports?profile=" + enc(PROFILE) + "&profileDigest=" + c.profile,
        "/reports/" + c.positive,
        "/reports/" + c.variantA,
        "/digests/" + c.evidence,
        "/digests/" + c.deletedEvidence,
        "/definitions/" + c.gone,
        "/reports/" + "0".repeat(64),
        "/reports?digestKind=content",
        "/profiles/abc",
        "/issuers/entry",
        "/issuers/entry?issuer=" + enc("https://nobody.example/"));
  }

  private static String visibleText(String html) {
    return TAG.matcher(html).replaceAll(" ");
  }

  // --- every page ---

  @Test
  void everyPageIsPlainHtmlWithTheSecurityHeadersAndTheLayout() throws Exception {
    for (String path : allPages()) {
      HttpResponse<String> response = catalogue.get(path);
      String html = response.body();
      assertThat(response.headers().firstValue("Content-Type"))
          .as(path)
          .hasValue("text/html;charset=utf-8");
      assertThat(response.headers().firstValue("Content-Security-Policy"))
          .as(path)
          .hasValue("default-src 'self'; frame-ancestors 'none'");
      assertThat(response.headers().firstValue("X-Content-Type-Options"))
          .as(path)
          .hasValue("nosniff");
      assertThat(response.headers().firstValue("Set-Cookie")).as(path).isEmpty();
      assertThat(html.toLowerCase(Locale.ROOT)).as(path).doesNotContain("<script");
      assertThat(HANDLER.matcher(html).find()).as("event handler on %s", path).isFalse();
      Matcher refs = ASSET_REF.matcher(html);
      int count = 0;
      while (refs.find()) {
        assertThat(refs.group(1)).as(path).startsWith("/static/");
        count++;
      }
      assertThat(count).as(path).isEqualTo(3);
      assertThat(html).as(path).startsWith("<!DOCTYPE html>").contains("<html lang=\"en\">");
      // header and footer (AC-4)
      assertThat(html)
          .as(path)
          .contains("<span>OFF Catalogue</span>")
          .contains(">Profiles</a>", ">Definitions</a>", ">Issuers</a>", ">Reports</a>")
          .contains("href=\"/openapi.json\"", "href=\"/dcat\"", Layout.SPECIFICATION_URL)
          .contains("This catalogue makes no claims about validity, trust or fitness.")
          .doesNotContain("class=\"operator\"");
      // AC-11: no wording of validity, trust or fitness; AC-10: never a sub
      assertThat(WORDS.matcher(visibleText(html)).find()).as("wording on %s", path).isFalse();
      assertThat(html).as(path).doesNotContain(LABELLED.sub(), UNLABELLED.sub());
      // outcomes are plain text: no colour classes for outcomes
      assertThat(html).as(path).doesNotContain("passed\" class", "class=\"ok", "class=\"fail");
    }
  }

  @Test
  void theNavigationMarksTheCurrentSection() throws Exception {
    assertThat(catalogue.get("/").body()).doesNotContain("aria-current");
    assertCurrent("/profiles", "Profiles");
    assertCurrent("/profiles/" + catalogue.profile, "Profiles");
    assertCurrent("/definitions", "Definitions");
    assertCurrent("/definitions/" + catalogue.check1, "Definitions");
    assertCurrent("/issuers", "Issuers");
    assertCurrent("/issuers/entry?issuer=" + enc(ISSUER), "Issuers");
    assertCurrent("/reports", "Reports");
    assertCurrent("/reports/" + catalogue.positive, "Reports");
  }

  private static void assertCurrent(String path, String label) throws Exception {
    String html = catalogue.get(path).body();
    assertThat(html).as(path).containsOnlyOnce("aria-current=\"page\"");
    assertThat(html).as(path).contains("aria-current=\"page\">" + label + "</a>");
  }

  @Test
  void storedMarkupIsShownAsText() throws Exception {
    // EC-1: name and description of a stored definition
    String html = catalogue.get("/definitions/" + catalogue.markup).body();
    assertThat(html)
        .doesNotContain(SCRIPT, IMG)
        .contains("Markup &lt;script&gt;alert(1)&lt;/script&gt;")
        .contains("&lt;img src=x onerror=alert(2)&gt;");
    String list = catalogue.get("/definitions").body();
    assertThat(list).doesNotContain(SCRIPT).contains("&lt;script&gt;");
    // parameters of a requirement as escaped JSON
    String profile = catalogue.get("/profiles/" + catalogue.profile).body();
    assertThat(profile).doesNotContain("<b>").contains("&lt;b&gt;").doesNotContain(SCRIPT);
  }

  @Test
  void typedPagesRedirectToThePageOfTheDigestsType() throws Exception {
    PageCatalogue c = catalogue;
    redirect("/profiles/" + c.check1, "/definitions/" + c.check1);
    redirect("/reports/" + c.check1, "/definitions/" + c.check1);
    redirect("/digests/" + c.check1, "/definitions/" + c.check1);
    redirect("/definitions/" + c.profile, "/profiles/" + c.profile);
    redirect("/digests/" + c.profile, "/profiles/" + c.profile);
    redirect("/definitions/" + c.positive, "/reports/" + c.positive);
    redirect("/digests/" + c.positive, "/reports/" + c.positive);
    redirect("/reports/" + c.evidence, "/digests/" + c.evidence);
    redirect("/profiles/" + c.evidence, "/digests/" + c.evidence);
  }

  private static void redirect(String from, String to) throws Exception {
    HttpResponse<String> response = catalogue.get(from);
    assertThat(response.statusCode()).as(from).isEqualTo(303);
    assertThat(response.headers().firstValue("Location")).as(from).hasValue(to);
  }

  @Test
  void refusedFiltersUnknownAndDeletedDigestsAnswerErrorPages() throws Exception {
    error("/reports?digestKind=content", 400, "MISSING_PARAMETER");
    error("/definitions?kind=other", 400, "INVALID_FILTER");
    error("/definitions?limit=0", 400, "INVALID_LIMIT");
    error("/issuers?cursor=nonsense", 400, "INVALID_CURSOR");
    error("/profiles/abc", 400, "INVALID_DIGEST");
    error("/issuers/entry", 400, "MISSING_PARAMETER");
    error("/reports/" + "0".repeat(64), 404, "ARTIFACT_NOT_FOUND");
    error("/digests/" + "1".repeat(64), 404, "ARTIFACT_NOT_FOUND");
    error("/issuers/entry?issuer=" + enc("https://nobody.example/"), 404, "ISSUER_NOT_FOUND");
    String gone = error("/definitions/" + catalogue.gone, 410, "ARTIFACT_DELETED");
    assertThat(gone).contains("deletedAt", "copyright");
    String evidence = error("/digests/" + catalogue.deletedEvidence, 410, "ARTIFACT_DELETED");
    assertThat(evidence).contains("personal-data");
  }

  private static String error(String path, int status, String code) throws Exception {
    HttpResponse<String> response = catalogue.get(path);
    assertThat(response.statusCode()).as(path).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type"))
        .as(path)
        .hasValue("text/html;charset=utf-8");
    assertThat(response.headers().firstValue("Cache-Control")).as(path).hasValue("no-store");
    assertThat(response.body()).as(path).contains(code).contains("<h1>" + status + " ");
    return response.body();
  }

  @Test
  void theApiStillAnswersProblemJson() throws Exception {
    HttpResponse<String> response = catalogue.get("/v1/definitions?kind=other");
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
  }

  // --- withdrawn, publisher ---

  @Test
  void withdrawnDigestsStayReachableWithAChip() throws Exception {
    String detail = catalogue.get("/definitions/" + catalogue.check2).body();
    assertThat(detail).contains("<span class=\"chip\">withdrawn</span>").contains("withdrawnAt");
    String list = catalogue.get("/definitions").body();
    assertThat(list).doesNotContain(catalogue.check2).doesNotContain(">withdrawn<");
    String included = catalogue.get("/definitions?withdrawn=include").body();
    assertThat(included).contains(catalogue.check2).contains(">withdrawn<");
    assertThat(included).contains("name=\"withdrawn\" value=\"include\" checked");
    // the versions of the id show the withdrawn one with its chip, too
    String current = catalogue.get("/definitions/" + catalogue.check1).body();
    assertThat(current).contains("/definitions/" + catalogue.check2).contains(">withdrawn<");
  }

  @Test
  void detailPagesShowThePublisherLabelButNeverTheSub() throws Exception {
    assertThat(catalogue.get("/definitions/" + catalogue.check1).body())
        .contains("<dt>Published by</dt><dd>Pipeline Lab</dd>");
    String unlabelled = catalogue.get("/definitions/" + catalogue.unlabelledDefinition).body();
    assertThat(unlabelled).doesNotContain("Published by").doesNotContain(UNLABELLED.sub());
  }

  // --- lists ---

  @Test
  void listsAreBookmarkableGetFormsWithPagingAndAnEmptySentence() throws Exception {
    for (String path : List.of("/profiles", "/definitions", "/issuers", "/reports")) {
      String html = catalogue.get(path).body();
      assertThat(html)
          .as(path)
          .contains("<form class=\"search\" method=\"get\" action=\"" + path + "\"");
      assertThat(html).as(path).doesNotContain("total");
    }
    String first = catalogue.get("/definitions?limit=2").body();
    assertThat(first).contains("rel=\"next\"").contains(">Next page</a>");
    Matcher next = Pattern.compile("href=\"([^\"]+)\" rel=\"next\"").matcher(first);
    assertThat(next.find()).isTrue();
    String nextUrl = next.group(1).replace("&amp;", "&");
    assertThat(nextUrl).startsWith("/definitions?limit=2&cursor=");
    List<String> seen = new ArrayList<>();
    String url = "/definitions?limit=2";
    for (int pages = 0; url != null && pages < 10; pages++) {
      String html = catalogue.get(url).body();
      Matcher rows = Pattern.compile("href=\"/definitions/([0-9a-f]{64})\"").matcher(html);
      while (rows.find()) {
        seen.add(rows.group(1));
      }
      Matcher more = Pattern.compile("href=\"([^\"]+)\" rel=\"next\"").matcher(html);
      url = more.find() ? more.group(1).replace("&amp;", "&") : null;
    }
    // all definitions that are neither withdrawn nor deleted, each once
    assertThat(seen)
        .containsExactlyInAnyOrder(
            catalogue.check1, catalogue.measure, catalogue.markup, catalogue.unlabelledDefinition);
    // the filter is kept in the next link
    String measurements = catalogue.get("/definitions?kind=measurement&limit=1").body();
    assertThat(measurements).contains(catalogue.measure).doesNotContain(catalogue.check1);
    assertThat(measurements).doesNotContain("rel=\"next\"");
    assertThat(
            catalogue
                .get("/definitions?prefix=" + enc("https://defs.example/") + "&limit=1")
                .body())
        .contains("prefix=https%3A%2F%2Fdefs.example%2F&amp;limit=1&amp;cursor=");
    // empty results: one sentence, no table
    String empty = catalogue.get("/definitions?prefix=" + enc("https://none.example/")).body();
    assertThat(empty).contains("No definition matches these filters.").doesNotContain("<table");
    assertThat(catalogue.get("/profiles?purpose=" + enc("https://none.example/")).body())
        .contains("No profile matches these filters.");
    assertThat(catalogue.get("/issuers?prefix=" + enc("https://none.example/")).body())
        .contains("No issuer matches this filter.");
    assertThat(catalogue.get("/reports?snapshotId=" + enc("https://none.example/")).body())
        .contains("No report matches these filters.");
    // empty form fields are left out like absent parameters
    assertThat(catalogue.get("/reports?snapshotId=&assetId=&digest=&digestKind=").statusCode())
        .isEqualTo(200);
  }

  // --- pages ---

  @Test
  void homeExplainsTheCatalogueAndSearchesReports() throws Exception {
    String html = catalogue.get("/").body();
    assertThat(html)
        .contains("<form class=\"search\" method=\"get\" action=\"/reports\"")
        .contains(
            "name=\"snapshotId\"", "name=\"assetId\"", "name=\"digest\"", "name=\"digestKind\"")
        .contains(
            "href=\"/profiles\"", "href=\"/definitions\"", "href=\"/issuers\"", "href=\"/reports\"")
        .contains("repository and discovery service");
  }

  @Test
  void profileListAndPage() throws Exception {
    String list = catalogue.get("/profiles").body();
    assertThat(list)
        .contains("Profile 1", PROFILE, PageCatalogue.PURPOSE, "/profiles/" + catalogue.profile);
    String page = catalogue.get("/profiles/" + catalogue.profile).body();
    assertThat(page)
        .contains(PROFILE, "Profile 1", PageCatalogue.PURPOSE, "storedAt")
        .contains(">dataset<", ">markup<", ">gone<")
        .contains("href=\"/definitions/" + catalogue.check1 + "\"")
        .contains("eq true (boolean)")
        .contains("\"dataset\": \"x\"")
        .contains("Reports for a snapshot")
        .contains("name=\"profile\" value=\"" + PROFILE + "\"")
        .contains("name=\"profileDigest\" value=\"" + catalogue.profile + "\"")
        .contains("href=\"/artifacts/sha256/" + catalogue.profile + "\"");
    // EC-5: the deleted definition keeps its pin; its link leads to the 410 page
    assertThat(page).contains("href=\"/definitions/" + catalogue.gone + "\"");
    assertThat(catalogue.get("/definitions/" + catalogue.gone).statusCode()).isEqualTo(410);
    // the profile filter on the definition
    assertThat(
            catalogue
                .get("/profiles?definition=" + enc(CHECK) + "&definitionDigest=" + catalogue.check1)
                .body())
        .contains(catalogue.profile);
  }

  @Test
  void definitionPage() throws Exception {
    String page = catalogue.get("/definitions/" + catalogue.check1).body();
    assertThat(page)
        .contains(CHECK, "Check 1", ">test<", "Passes if the data conforms.")
        .contains("\"type\": \"object\"")
        .contains("href=\"/profiles/" + catalogue.profile + "\"")
        .contains(
            "href=\"/reports?definition="
                + enc(CHECK).replace("&", "&amp;")
                + "&amp;definitionDigest="
                + catalogue.check1
                + "\"")
        .contains("href=\"/artifacts/sha256/" + catalogue.check1 + "\"");
    String measure = catalogue.get("/definitions/" + catalogue.measure).body();
    assertThat(measure)
        .contains(">measurement<", "decimal", "http://qudt.org/vocab/unit/PERCENT")
        .contains("No profile pins this digest.");
  }

  @Test
  void issuerListAndPage() throws Exception {
    String list = catalogue.get("/issuers").body();
    assertThat(list)
        .contains(ISSUER)
        .contains("href=\"/issuers/entry?issuer=" + enc(ISSUER) + "\"")
        // EC-3: & and non-ASCII characters percent-encoded in the link, escaped in the text
        .contains("href=\"/issuers/entry?issuer=" + enc(ODD_ISSUER) + "\"")
        .contains("https://issuer.test/k?a=1&amp;b=z%C3%BCrich");
    String page = catalogue.get("/issuers/entry?issuer=" + enc(ISSUER)).body();
    assertThat(page)
        .contains(ISSUER, "https://issuer.test/keys/1", "firstReportAt", "lastReportAt")
        .contains("implies no trust")
        .contains("href=\"/reports?issuer=" + enc(ISSUER) + "\"");
    String odd = catalogue.get("/issuers/entry?issuer=" + enc(ODD_ISSUER)).body();
    assertThat(odd).contains("odd-1").contains("href=\"/reports?issuer=" + enc(ODD_ISSUER) + "\"");
    assertThat(catalogue.get("/reports?issuer=" + enc(ODD_ISSUER)).body())
        .contains(catalogue.odd)
        .doesNotContain(catalogue.positive);
  }

  @Test
  void reportListShowsCandidatesVariantsAndMatches() throws Exception {
    String list = catalogue.get("/reports").body();
    assertThat(list)
        .contains("candidates")
        .contains(
            "/reports/" + catalogue.positive,
            "/reports/" + catalogue.variantA,
            "/reports/" + catalogue.variantB)
        .contains(ASSET + "/snapshots/s1")
        .contains("2026-11-02T10:00:00Z", "2027-11-02T10:00:00Z")
        .contains("Equivocating variant");
    String profiled =
        catalogue
            .get("/reports?profile=" + enc(PROFILE) + "&profileDigest=" + catalogue.profile)
            .body();
    assertThat(profiled).contains("dataset");
  }

  @Test
  void reportPageShowsBindingStatementsRefsAndPayload() throws Exception {
    String page = catalogue.get("/reports/" + catalogue.positive).body();
    assertThat(page)
        .contains("https://issuer.test/r/1")
        .contains("href=\"/issuers/entry?issuer=" + enc(ISSUER) + "\"")
        .contains("https://issuer.test/keys/1")
        .contains(ASSET + "/geopackage", ASSET + "/snapshots/s1", "content")
        .contains("issuedAt", "validFrom", "validUntil")
        .contains("href=\"/definitions/" + catalogue.check1 + "\"")
        // the evidence the OFC holds is linked, the method it does not hold is not (EC-7)
        .contains("href=\"/digests/" + catalogue.evidence + "\"")
        .contains(UNHELD)
        .doesNotContain("href=\"/digests/" + UNHELD + "\"")
        .contains("Readable view, the artifact is the stored bytes.")
        .contains("\"credentialSubject\": {")
        .contains("href=\"/artifacts/sha256/" + catalogue.positive + "\"");
    assertThat(page).doesNotContain("another report with the same");
  }

  @Test
  void statementsShowWhatTheyFoundAsPlainText() throws Exception {
    String test = catalogue.get("/reports/" + catalogue.positive).body();
    assertThat(test)
        .contains("<th scope=\"col\">Result</th>", "<dt>outcome</dt>", "<dd>earl:passed</dd>");
    String measurement = catalogue.get("/reports/" + catalogue.odd).body();
    assertThat(measurement)
        .contains("<dt>value</dt>", "<dd>0.973 (decimal)</dd>")
        .contains("<dt>unit</dt>", "<dd class=\"mono\">http://qudt.org/vocab/unit/UNITLESS</dd>")
        .contains("<dt>executionStatus</dt>", "<dd>completed</dd>")
        .contains("<summary>details</summary>", "\"rasterCount\": \"1312\"");
  }

  @Test
  void aReportCloseToOneMebibyteIsShownInFull() throws Exception {
    HttpResponse<String> response = catalogue.get("/reports/" + catalogue.large);
    assertThat(response.statusCode()).isEqualTo(200);
    String page = response.body();
    // the readable view and the details both show the whole payload, up to its last member
    assertThat(page).contains(PageCatalogue.LARGE_END).contains("\"limitations\": []");
    assertThat(page.length()).isGreaterThan(2 * PageCatalogue.LARGE_FILLER);
  }

  @Test
  void equivocatingVariantsLinkEachOther() throws Exception {
    String a = catalogue.get("/reports/" + catalogue.variantA).body();
    String b = catalogue.get("/reports/" + catalogue.variantB).body();
    assertThat(a).contains("href=\"/reports/" + catalogue.variantB + "\"");
    assertThat(b).contains("href=\"/reports/" + catalogue.variantA + "\"");
    assertThat(a)
        .contains("same id")
        .doesNotContain("href=\"/reports/" + catalogue.positive + "\"");
  }

  @Test
  void digestPageShowsOtherArtifacts() throws Exception {
    String page = catalogue.get("/digests/" + catalogue.evidence).body();
    assertThat(page)
        .contains(catalogue.evidence, ">evidence<", "application/json", "storedAt")
        .contains("<dt>Published by</dt><dd>Pipeline Lab</dd>")
        .contains("This artifact is held without an id.")
        .contains("href=\"/artifacts/sha256/" + catalogue.evidence + "\"");
  }

  @Test
  void staticFilesAreServedFromTheWhitelistOnly() throws Exception {
    HttpResponse<byte[]> css = catalogue.getBytes("/static/ofc.css");
    assertThat(css.statusCode()).isEqualTo(200);
    assertThat(css.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/css");
    assertThat(css.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
    for (String file :
        List.of(
            "/static/logo.svg",
            "/static/LOGO-LICENSE.txt",
            "/static/fonts/README.txt",
            "/static/fonts/OFL-Bricolage-Grotesque.txt",
            "/static/fonts/OFL-Schibsted-Grotesk.txt",
            "/static/fonts/bricolage-grotesque-700.woff2",
            "/static/fonts/schibsted-grotesk-400-600.woff2")) {
      assertThat(catalogue.getBytes(file).statusCode()).as(file).isEqualTo(200);
    }
    assertThat(catalogue.getBytes("/static/../pom.xml").statusCode()).isEqualTo(404);
    assertThat(catalogue.getBytes("/static/other.css").statusCode()).isEqualTo(404);
  }
}
