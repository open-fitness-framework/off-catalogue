package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AC-29 (and AC-12, AC-20, AC-21): GET /v1/publisher against the built image with ES256 and RS256
 * gateway keys generated at test time; the JWKS is served from the runner. Every response is
 * checked against the OpenAPI document.
 */
class PublisherE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();

  private static Map<String, Object> claims(String sub) {
    return TestGateway.claims(
        TestEnvironment.gatewayIssuer(), TestEnvironment.gatewayAudience(), sub);
  }

  private static HttpResponse<byte[]> publisher(String token) throws Exception {
    return Api.get("/v1/publisher", "Authorization", "Bearer " + token);
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertUnauthorized(HttpResponse<byte[]> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    assertThat(json(response).path("code").asString()).isEqualTo("AUTHENTICATION_FAILED");
  }

  @Test
  void answersAnEs256PublisherWithLabel() throws Exception {
    TestGateway gateway = TestEnvironment.gateway();
    Map<String, Object> claims = claims("e2e-publisher-" + RUN);
    claims.put("roles", List.of("ofc:publish"));
    claims.put(TestEnvironment.gatewayLabelClaim(), "E2E Lab");

    HttpResponse<byte[]> response = publisher(gateway.es256(claims));

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    JsonNode body = json(response);
    assertThat(body.path("sub").asString()).isEqualTo("e2e-publisher-" + RUN);
    assertThat(body.path("publisher").asBoolean()).isTrue();
    assertThat(body.path("label").asString()).isEqualTo("E2E Lab");
  }

  @Test
  void answersAnRs256CallerWithoutRoleOrLabel() throws Exception {
    TestGateway gateway = TestEnvironment.gateway();
    Map<String, Object> claims = claims("e2e-reader-" + RUN);
    claims.put("roles", "ofc:read");

    HttpResponse<byte[]> response = publisher(gateway.rs256(claims));

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json(response);
    assertThat(body.path("publisher").asBoolean()).isFalse();
    assertThat(body.has("label")).isFalse();
  }

  @Test
  void answersAnRs256PublisherWithoutLabelAndAnEs256ReaderWithLabel() throws Exception {
    TestGateway gateway = TestEnvironment.gateway();
    Map<String, Object> publisher = claims("e2e-p2-" + RUN);
    publisher.put("roles", List.of("other", "ofc:publish"));
    JsonNode body = json(publisher(gateway.rs256(publisher)));
    assertThat(body.path("publisher").asBoolean()).isTrue();
    assertThat(body.has("label")).isFalse();

    Map<String, Object> reader = claims("e2e-r2-" + RUN);
    reader.put(TestEnvironment.gatewayLabelClaim(), "Reader Org");
    body = json(publisher(gateway.es256(reader)));
    assertThat(body.path("publisher").asBoolean()).isFalse();
    assertThat(body.path("label").asString()).isEqualTo("Reader Org");
  }

  @Test
  void refusesInvalidTokens() throws Exception {
    TestGateway gateway = TestEnvironment.gateway();
    long now = Instant.now().getEpochSecond();
    Map<String, Object> expired = claims("e2e");
    expired.put("exp", now - 300);
    Map<String, Object> wrongIssuer = claims("e2e");
    wrongIssuer.put("iss", "https://not-the-gateway.test/");
    Map<String, Object> wrongAudience = claims("e2e");
    wrongAudience.put("aud", "someone-else");

    assertUnauthorized(publisher(gateway.es256(expired)));
    assertUnauthorized(publisher(gateway.rs256(wrongIssuer)));
    assertUnauthorized(publisher(gateway.es256(wrongAudience)));
    assertUnauthorized(
        publisher(gateway.token(TestGateway.header("ES256", "unknown-kid-" + RUN), claims("e2e"))));
    assertUnauthorized(
        publisher(gateway.token(TestGateway.header("none", TestGateway.EC_KID), claims("e2e"))));
    assertUnauthorized(Api.get("/v1/publisher"));
  }

  @Test
  void publicResponsesShowTheLabelButNeverTheSub() throws Exception {
    String sub = "e2e-private-sub-" + RUN;
    String id = "https://example.org/e2e/" + RUN + "/labelled";
    Sha256 digest =
        TestEnvironment.store()
            .store(
                new Publisher(sub, "E2E Label"),
                new StoreRequest("profile", "application/json", id, null),
                new ByteArrayInputStream(
                    ("{\"labelled\":\"" + RUN + "\"}").getBytes(StandardCharsets.UTF_8)))
            .digest();

    HttpResponse<byte[]> metadata = Api.get("/v1/artifacts/sha256/" + digest.hex());
    HttpResponse<byte[]> versions =
        Api.get("/v1/artifacts?id=" + java.net.URLEncoder.encode(id, StandardCharsets.UTF_8));

    assertThat(json(metadata).path("publisherLabel").asString()).isEqualTo("E2E Label");
    assertThat(json(versions).path("items").get(0).path("publisherLabel").asString())
        .isEqualTo("E2E Label");
    for (HttpResponse<byte[]> response : List.of(metadata, versions)) {
      assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain(sub);
    }
  }
}
