package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openfitnessframework.off.catalogue.examples.Examples;
import org.openfitnessframework.off.catalogue.examples.Json;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-11 AC-9 to AC-14: discovery for each documented request of the vendored specification
 * examples, against the example environment ({@code deploy/compose.examples.yml}) after its loader
 * ran. Every expected value comes from the vendored files: the requests, profiles, definitions and
 * credentials, and the reports signed now with the examples' TEST-ONLY keys. Every response is
 * checked against the OpenAPI document. Runs only in the example environment's CI run ({@code
 * deploy/examples/e2e.sh} sets {@code OFC_E2E_EXAMPLES=true}).
 */
class ExamplesE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static @Nullable Examples examples;
  private static final Map<String, byte[]> SIGNED = new LinkedHashMap<>();

  @BeforeAll
  static void onlyInTheExampleEnvironment() {
    assumeTrue(
        "true".equals(System.getenv("OFC_E2E_EXAMPLES")),
        "OFC_E2E_EXAMPLES is not set: no example environment (deploy/examples/e2e.sh)");
    Examples read = examples();
    for (Examples.Report report : read.reports()) {
      byte[] jws = report.sign();
      assertThat(Examples.sha256(jws)).as(report.name()).isEqualTo(report.digest());
      SIGNED.put(report.digest(), jws);
    }
  }

  private static synchronized Examples examples() {
    Examples existing = examples;
    if (existing == null) {
      String configured = System.getenv("OFC_EXAMPLES_DIR");
      Path dir =
          configured == null || configured.isBlank()
              ? Path.of("..", "vendor", "off-specification", "examples")
              : Path.of(configured);
      existing = Examples.read(dir);
      examples = existing;
    }
    return existing;
  }

  static Stream<Arguments> requests() {
    if (!"true".equals(System.getenv("OFC_E2E_EXAMPLES"))) {
      return Stream.of(Arguments.of("skipped", null));
    }
    return examples().requests().stream().map(r -> Arguments.of(r.name(), r));
  }

  // ---- helpers ------------------------------------------------------------------------------

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static JsonNode ok(String url) throws Exception {
    HttpResponse<byte[]> response = Api.get(url);
    assertThat(response.statusCode())
        .as("%s: %s", url, new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /** Every item of every page, following {@code next}. */
  private static List<JsonNode> all(String first) throws Exception {
    List<JsonNode> items = new ArrayList<>();
    @Nullable String url = first;
    int pages = 0;
    while (url != null) {
      assertThat(pages++).as("pages of %s", first).isLessThan(100);
      JsonNode body = ok(url);
      body.path("items").forEach(items::add);
      if (body.has("next")) {
        String next = body.path("next").asString();
        url = next.substring(next.indexOf("/v1/"));
      } else {
        url = null;
      }
    }
    return items;
  }

  private static byte[] bytes(String digest) throws Exception {
    HttpResponse<byte[]> response = Api.get("/artifacts/sha256/" + digest);
    assertThat(response.statusCode()).as("GET /artifacts/sha256/%s", digest).isEqualTo(200);
    return response.body();
  }

  private static Map<String, Object> object(Map<String, Object> parent, String name) {
    return Json.object(parent, name);
  }

  private static String digestOf(Map<String, Object> ref) {
    return Json.string(object(ref, "digest"), "value");
  }

  /** The vendored file with this digest, in any example. */
  private static byte[] vendored(String digest) throws Exception {
    for (Examples.Example example : examples().examples()) {
      var artifact = example.byDigest(digest);
      if (artifact.isPresent()) {
        return Files.readAllBytes(example.dir().resolve(artifact.get().path()));
      }
    }
    throw new AssertionError("no vendored file with digest " + digest);
  }

  private static Map<String, Object> profileOf(Examples.Request request) throws Exception {
    return Json.object(
        Json.parse(vendored(digestOf(object(request.json(), "profile")))), "profile");
  }

  /** The digests held by the example environment: definitions, profiles, reports. */
  private static Set<String> held() {
    Set<String> held = new TreeSet<>();
    examples().definitions().forEach(d -> held.add(d.digest()));
    examples().profiles().forEach(d -> held.add(d.digest()));
    examples().reports().forEach(r -> held.add(r.digest()));
    return held;
  }

  /** Every {@code sha-256} digest value pinned anywhere in a document. */
  private static void pinned(Object value, Set<String> out) {
    if (value instanceof Map<?, ?> map) {
      Object digest = map.get("digest");
      if (digest instanceof Map<?, ?> d
          && "sha-256".equals(d.get("algorithm"))
          && d.get("value") instanceof String hex) {
        out.add(hex);
      }
      map.values().forEach(v -> pinned(v, out));
    } else if (value instanceof List<?> list) {
      list.forEach(v -> pinned(v, out));
    }
  }

  private static JsonValue offJson(Object value) {
    Validation<JsonValue> parsed =
        OffJson.parse(Json.write(value).getBytes(StandardCharsets.UTF_8));
    assertThat(parsed.isValid()).isTrue();
    return parsed.value();
  }

  private static byte[] jcs(Object value) {
    Validation<byte[]> canonical = Jcs.write(offJson(value));
    assertThat(canonical.isValid()).isTrue();
    return canonical.value();
  }

  /**
   * Whether a record pins the statement: same definition id + digest, parameters equal after JCS.
   */
  private static boolean carries(Map<String, Object> record, Map<String, Object> statement) {
    Map<String, Object> def = object(statement, "definition");
    Map<String, Object> pinnedDef = object(record, "definition");
    if (!Json.string(def, "id").equals(Json.string(pinnedDef, "id"))
        || !digestOf(def).equals(digestOf(pinnedDef))) {
      return false;
    }
    Object expected = Json.member(statement, "parameters").orElse(Map.of());
    Object actual = Json.member(record, "parameters").orElse(Map.of());
    return java.util.Arrays.equals(jcs(expected), jcs(actual));
  }

  private static Map<String, Object> offReport(Examples.Report report) {
    return object(object(report.credential(), "credentialSubject"), "offReport");
  }

  // ---- the scenario checks ------------------------------------------------------------------

  /** AC-9: the profile is found by the request's purpose, with the vendored bytes. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void profileByPurpose(String name, Examples.Request request) throws Exception {
    String purpose = Json.string(request.json(), "purpose");
    String digest = digestOf(object(request.json(), "profile"));
    List<String> found = new ArrayList<>();
    for (JsonNode item : all("/v1/profiles?purpose=" + enc(purpose))) {
      found.add(item.path("digest").path("value").asString());
    }
    assertThat(found).as(name).contains(digest);
    assertThat(bytes(digest)).as(name).isEqualTo(vendored(digest));
  }

  /** AC-10: every pinned definition resolves by id + digest; the profile is found by it. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void definitionsResolve(String name, Examples.Request request) throws Exception {
    String profileDigest = digestOf(object(request.json(), "profile"));
    List<Object> requirements = Json.array(profileOf(request), "requirements");
    assertThat(requirements).isNotEmpty();
    for (Object requirement : requirements) {
      Map<String, Object> definition =
          object(object(Json.object(requirement, "requirement"), "statement"), "definition");
      String id = Json.string(definition, "id");
      String digest = digestOf(definition);
      HttpResponse<byte[]> resolved =
          Api.get("/v1/artifacts/resolve?id=" + enc(id) + "&digest=" + digest);
      assertThat(resolved.statusCode()).as("%s: resolve %s", name, id).isEqualTo(308);
      String location = resolved.headers().firstValue("Location").orElseThrow();
      assertThat(location).endsWith("/artifacts/sha256/" + digest);
      assertThat(bytes(digest)).as("%s: %s", name, id).isEqualTo(vendored(digest));
      List<String> profiles = new ArrayList<>();
      for (JsonNode item : all("/v1/profiles?definition=" + enc(id))) {
        profiles.add(item.path("digest").path("value").asString());
      }
      assertThat(profiles).as("%s: profiles pinning %s", name, id).contains(profileDigest);
    }
  }

  /**
   * AC-11: an asset search, keeping reports with {@code validFrom} at or before {@code
   * evaluatedAt}, gives exactly the pinned reports (EC-6, EC-7), with the pinned JWS bytes.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void assetSearchGivesThePinnedReports(String name, Examples.Request request) throws Exception {
    String assetId = Json.string(object(request.json(), "subject"), "assetId");
    Instant evaluatedAt = Instant.parse(Json.string(request.json(), "evaluatedAt"));
    Set<String> kept = new TreeSet<>();
    for (JsonNode item : all("/v1/reports?assetId=" + enc(assetId))) {
      if (!Instant.parse(item.path("validFrom").asString()).isAfter(evaluatedAt)) {
        kept.add(item.path("digest").path("value").asString());
      }
    }
    Set<String> expected = new TreeSet<>();
    for (Object resource : Json.array(request.json(), "reportResources")) {
      expected.add(digestOf(Json.object(resource, "reportResource")));
    }
    assertThat(kept).as(name).isEqualTo(expected);
    for (String digest : expected) {
      byte[] served = bytes(digest);
      assertThat(Examples.sha256(served)).isEqualTo(digest);
      assertThat(served).as("%s: JWS %s", name, digest).isEqualTo(SIGNED.get(digest));
    }
  }

  /**
   * AC-12: a search by snapshot and profile lists every report of the example about that snapshot,
   * each with exactly the requirements one of its records carries the statement of.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void snapshotAndProfileSearch(String name, Examples.Request request) throws Exception {
    String snapshotId = Json.string(object(request.json(), "subject"), "snapshotId");
    Map<String, Object> profile = profileOf(request);
    String profileDigest = digestOf(object(request.json(), "profile"));
    Map<String, Set<String>> expected = new LinkedHashMap<>();
    for (Examples.Report report : examples().reports()) {
      if (!report.example().equals(request.example())) {
        continue;
      }
      Map<String, Object> offReport = offReport(report);
      if (!snapshotId.equals(Json.string(object(offReport, "subject"), "snapshotId"))) {
        continue;
      }
      Set<String> matches = new TreeSet<>();
      for (Object requirement : Json.array(profile, "requirements")) {
        Map<String, Object> r = Json.object(requirement, "requirement");
        Map<String, Object> statement = object(r, "statement");
        for (Object record : Json.array(offReport, "assertions")) {
          if (carries(Json.object(record, "record"), statement)) {
            matches.add(Json.string(r, "id"));
          }
        }
      }
      assertThat(matches).as("%s: %s matches the profile", name, report.name()).isNotEmpty();
      expected.put(report.digest(), matches);
    }
    assertThat(expected).as(name).isNotEmpty();
    Map<String, Set<String>> listed = new LinkedHashMap<>();
    String url =
        "/v1/reports?snapshotId="
            + enc(snapshotId)
            + "&profile="
            + enc(Json.string(profile, "id"))
            + "&profileDigest="
            + profileDigest;
    for (JsonNode item : all(url)) {
      Set<String> matches = new TreeSet<>();
      item.path("matches").forEach(m -> matches.add(m.asString()));
      listed.put(item.path("digest").path("value").asString(), matches);
    }
    assertThat(listed).as(name).isEqualTo(expected);
  }

  /**
   * AC-13: the trust policy and every other artifact the request, its profile, the definitions and
   * its reports pin that the OFC does not hold answer {@code 404} by digest.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void unheldPinsAnswer404(String name, Examples.Request request) throws Exception {
    Set<String> pins = new LinkedHashSet<>();
    pinned(request.json(), pins);
    pinned(profileOf(request), pins);
    for (Object requirement : Json.array(profileOf(request), "requirements")) {
      String def =
          digestOf(
              object(object(Json.object(requirement, "requirement"), "statement"), "definition"));
      pinned(Json.parse(vendored(def)), pins);
    }
    for (Object resource : Json.array(request.json(), "reportResources")) {
      String digest = digestOf(Json.object(resource, "reportResource"));
      for (Examples.Report report : examples().reports()) {
        if (report.digest().equals(digest)) {
          pinned(report.credential(), pins);
        }
      }
    }
    pins.removeAll(held());
    String trustPolicy = digestOf(object(request.json(), "trustPolicy"));
    assertThat(pins).as(name).contains(trustPolicy);
    for (String digest : pins) {
      HttpResponse<byte[]> response = Api.get("/artifacts/sha256/" + digest);
      assertThat(response.statusCode()).as("%s: %s", name, digest).isEqualTo(404);
    }
  }

  /** AC-14: the issuer directory lists the example issuers with their JWKS URL and kids. */
  @Test
  void issuerDirectoryListsTheExampleIssuers() throws Exception {
    Map<String, Set<String>> expected = new LinkedHashMap<>();
    examples()
        .issuers()
        .forEach((issuer, keys) -> {
          Set<String> kids = new TreeSet<>();
          keys.forEach(k -> kids.add(String.valueOf(k.get("kid"))));
          expected.put(issuer, kids);
        });
    Map<String, Set<String>> listed = new LinkedHashMap<>();
    for (JsonNode item : all("/v1/issuers")) {
      String issuer = item.path("issuer").asString();
      assertThat(item.path("jwksUrl").asString()).as(issuer).isEqualTo(issuer);
      Set<String> kids = new TreeSet<>();
      item.path("kids").forEach(k -> kids.add(k.path("kid").asString()));
      listed.put(issuer, kids);
    }
    assertThat(listed).isEqualTo(expected);
  }
}
