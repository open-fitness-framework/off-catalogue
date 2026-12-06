package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-7 AC-21 (and AC-1 to AC-13, AC-16, AC-18): POST /v1/reports against the built image. The
 * issuer keys are generated now, the issuer JWKS is served over HTTPS from the runner with the
 * throwaway test CA of the test environment, and the gateway keys are those of PROJ-5. Every
 * response is checked against the OpenAPI document; every stored report is downloaded again and
 * compared byte for byte.
 */
class ReportIngestE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-report-publisher-" + RUN;
  private static final String VC = "application/vc+jwt";

  /** Every report stored by this class, checked at the end (byte-identical download). */
  private static final List<byte[]> STORED = new ArrayList<>();

  private static String token() {
    Map<String, Object> claims =
        TestGateway.claims(
            TestEnvironment.gatewayIssuer(), TestEnvironment.gatewayAudience(), PUBLISHER);
    claims.put("roles", List.of("ofc:publish"));
    return TestEnvironment.gateway().es256(claims);
  }

  private static HttpResponse<byte[]> publish(byte[] jws) throws Exception {
    return Api.post(
        "/v1/reports",
        HttpRequest.BodyPublishers.ofByteArray(jws),
        "Authorization",
        "Bearer " + token(),
        "Content-Type",
        VC);
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static String code(HttpResponse<byte[]> response) {
    return json(response).path("code").asString();
  }

  /** A new issuer of this run: its key and its JWKS served at a path never seen before. */
  private record Issuer(String uri, TestReports.IssuerKey key) {
    byte[] report(String id, int variant) {
      return TestReports.sign(key, TestReports.payload(uri, id, variant));
    }
  }

  private static Issuer issuer(String name) {
    TestIssuer server = TestIssuer.get();
    String path = "/issuers/" + RUN + "/" + name + "/jwks";
    String uri = server.uri(path);
    TestReports.IssuerKey key = TestReports.generate(uri + "/key-1");
    server.serveJwks(path, TestReports.jwksOf(key));
    return new Issuer(uri, key);
  }

  private static String id(String name) {
    return "https://reports.example/" + RUN + "/" + name;
  }

  private static JsonNode created(byte[] jws) throws Exception {
    HttpResponse<byte[]> response = publish(jws);
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(201);
    String hex = Sha256.of(jws).hex();
    assertThat(response.headers().firstValue("Location"))
        .hasValueSatisfying(l -> assertThat(l).endsWith("/v1/artifacts/sha256/" + hex));
    synchronized (STORED) {
      STORED.add(jws);
    }
    return json(response);
  }

  @Test
  void storesAReportOfANeverSeenIssuerAndAnswersAnIdenticalReingestWith200() throws Exception {
    Issuer issuer = issuer("new");
    byte[] jws = issuer.report(id("new"), 1);

    JsonNode body = created(jws);
    assertThat(body.path("artifactType").asString()).isEqualTo("report");
    assertThat(body.path("mediaType").asString()).isEqualTo(VC);
    assertThat(body.path("report").path("id").asString()).isEqualTo(id("new"));
    assertThat(body.path("report").path("issuer").asString()).isEqualTo(issuer.uri());
    assertThat(body.path("report").path("kid").asString()).isEqualTo(issuer.key().kid());
    assertThat(body.path("report").path("equivocation").asBoolean()).isFalse();

    HttpResponse<byte[]> again = publish(jws);
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(json(again)).isEqualTo(body);
    // The metadata endpoint has the same report object
    assertThat(json(Api.get("/v1/artifacts/sha256/" + Sha256.of(jws).hex())).path("report"))
        .isEqualTo(body.path("report"));
  }

  @Test
  void storesAResignedReportWithoutEquivocation() throws Exception {
    Issuer issuer = issuer("resigned");
    byte[] payload = TestReports.payload(issuer.uri(), id("resigned"), 1);
    JsonNode first = created(TestReports.sign(issuer.key(), payload));
    byte[] spaced =
        new String(payload, StandardCharsets.UTF_8)
            .replace("{\"@context\"", "{ \"@context\"")
            .getBytes(StandardCharsets.UTF_8);
    JsonNode second = created(TestReports.sign(issuer.key(), spaced));

    assertThat(second.path("digest")).isNotEqualTo(first.path("digest"));
    assertThat(second.path("report").path("equivocation").asBoolean()).isFalse();
    String firstHex = first.path("digest").path("value").asString();
    assertThat(
            json(Api.get("/v1/artifacts/sha256/" + firstHex))
                .path("report")
                .path("equivocation")
                .asBoolean())
        .isFalse();
  }

  @Test
  void flagsBothVariantsOfAnEquivocation() throws Exception {
    Issuer issuer = issuer("equivocation");
    JsonNode first = created(issuer.report(id("equivocation"), 1));
    JsonNode second = created(issuer.report(id("equivocation"), 2));

    assertThat(second.path("report").path("equivocation").asBoolean()).isTrue();
    String firstHex = first.path("digest").path("value").asString();
    assertThat(
            json(Api.get("/v1/artifacts/sha256/" + firstHex))
                .path("report")
                .path("equivocation")
                .asBoolean())
        .isTrue();
    // Both variants are held under the report id
    JsonNode versions = json(Api.get("/v1/artifacts?id=" + id("equivocation")));
    assertThat(versions.path("items")).hasSize(2);
  }

  @Test
  void refusesAForgedReportAndAnUnknownKid() throws Exception {
    Issuer issuer = issuer("forged");
    TestReports.IssuerKey forger = TestReports.generate(issuer.key().kid());
    HttpResponse<byte[]> forged =
        publish(TestReports.sign(forger, TestReports.payload(issuer.uri(), id("forged"), 1)));
    assertThat(forged.statusCode()).isEqualTo(422);
    assertThat(code(forged)).isEqualTo("REPORT_REJECTED");
    assertThat(json(forged).path("violations").get(0).path("code").asString())
        .isEqualTo("INVALID_SIGNATURE");

    TestReports.IssuerKey other = TestReports.generate(issuer.uri() + "/unknown");
    HttpResponse<byte[]> unknown =
        publish(TestReports.sign(other, TestReports.payload(issuer.uri(), id("unknown"), 1)));
    assertThat(unknown.statusCode()).isEqualTo(422);
    assertThat(json(unknown).path("violations").get(0).path("code").asString())
        .isEqualTo("UNKNOWN_KEY");
  }

  @Test
  void refusesAnIssuerUriAnswering404() throws Exception {
    TestIssuer server = TestIssuer.get();
    String uri = server.uri("/issuers/" + RUN + "/missing/jwks");
    TestReports.IssuerKey key = TestReports.generate(uri + "/key-1");
    HttpResponse<byte[]> response =
        publish(TestReports.sign(key, TestReports.payload(uri, id("missing"), 1)));
    assertThat(response.statusCode()).isEqualTo(422);
    assertThat(code(response)).isEqualTo("ISSUER_JWKS_UNUSABLE");
  }

  @Test
  void answers503ForAnUnreachableIssuer() throws Exception {
    String uri = TestIssuer.get().unreachable("/issuers/" + RUN + "/down/jwks");
    TestReports.IssuerKey key = TestReports.generate(uri + "/key-1");
    HttpResponse<byte[]> response =
        publish(TestReports.sign(key, TestReports.payload(uri, id("down"), 1)));
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(code(response)).isEqualTo("ISSUER_JWKS_UNAVAILABLE");
    assertThat(response.headers().firstValue("Retry-After")).isPresent();
    assertThat(json(Api.get("/v1/artifacts?id=" + id("down"))).path("items")).isEmpty();
  }

  @Test
  void refusesOtherMediaTypesBeforeTheBody() throws Exception {
    HttpResponse<byte[]> response =
        Api.post(
            "/v1/reports",
            HttpRequest.BodyPublishers.ofString("x.y.z"),
            "Authorization",
            "Bearer " + token(),
            "Content-Type",
            "application/vc+jwt; charset=utf-8");
    assertThat(response.statusCode()).isEqualTo(415);
    assertThat(code(response)).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }

  @AfterAll
  static void everyStoredReportDownloadsByteIdentical() throws Exception {
    List<byte[]> stored;
    synchronized (STORED) {
      stored = List.copyOf(STORED);
    }
    for (byte[] jws : stored) {
      HttpResponse<byte[]> download = Api.get("/artifacts/sha256/" + Sha256.of(jws).hex());
      assertThat(download.statusCode()).isEqualTo(200);
      assertThat(download.body()).isEqualTo(jws);
      assertThat(download.headers().firstValue("Content-Type")).hasValue(VC);
    }
    assertThat(URI.create(TestEnvironment.baseUrl())).isNotNull();
  }
}
