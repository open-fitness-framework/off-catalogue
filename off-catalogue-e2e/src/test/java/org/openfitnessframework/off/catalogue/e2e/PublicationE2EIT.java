package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-6 AC-18: POST /v1/definitions and /v1/profiles against the built image with the gateway keys
 * of PROJ-5, generated at test time. Every response is checked against the OpenAPI document; every
 * stored document is downloaded again and compared byte for byte.
 */
class PublicationE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-publisher-" + RUN;
  private static final String OTHER = "e2e-other-publisher-" + RUN;
  private static final String UNIT = "http://qudt.org/vocab/unit/PERCENT";

  private static String id(String name) {
    return "https://example.org/e2e/" + RUN + "/" + name;
  }

  private static String measurement(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"measurement\",\"name\":\"Accuracy\",\"assessedProperty\":\"accuracy\","
        + "\"parameterSchema\":{\"type\":\"object\",\"properties\":{\"dataset\":"
        + "{\"type\":\"string\"}},\"required\":[\"dataset\"],\"additionalProperties\":false},"
        + "\"interpretation\":\"Share of correct answers.\",\"indeterminateCases\":[],"
        + "\"valueType\":\"decimal\",\"unit\":\""
        + UNIT
        + "\"}";
  }

  private static String smokeTest(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"test\",\"name\":\"Smoke test\",\"assessedProperty\":\"starts\","
        + "\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Passes if the system starts.\",\"indeterminateCases\":[]}";
  }

  private static String pin(String id, String document) {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + Sha256.of(bytes(document)).hex()
        + "\"}}";
  }

  private static String accuracyRequirement(String id, String pin, String parameters) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Accuracy.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":"
        + parameters
        + "},\"condition\":{\"operator\":\"gte\",\"expected\":{\"type\":\"decimal\","
        + "\"value\":\"90\",\"unit\":\""
        + UNIT
        + "\"}}}";
  }

  private static String smokeRequirement(String id, String pin) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Starts.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":{}},\"condition\":{\"operator\":\"eq\",\"expected\":"
        + "{\"type\":\"boolean\",\"value\":true}}}";
  }

  private static String profile(String id, String version, String requirements) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"name\":\"Triage\",\"purpose\":{\"id\":\"https://example.org/purposes/triage\","
        + "\"description\":\"Triage.\"},\"requirements\":["
        + requirements
        + "]}";
  }

  private static byte[] bytes(String document) {
    return document.getBytes(StandardCharsets.UTF_8);
  }

  private static HttpResponse<byte[]> publish(String sub, String path, String document)
      throws IOException, InterruptedException {
    return Api.post(
        path,
        HttpRequest.BodyPublishers.ofByteArray(bytes(document)),
        "Authorization",
        "Bearer " + UploadE2EIT.token(sub, true),
        "Content-Type",
        "application/json");
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertStatus(HttpResponse<byte[]> response, int status) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertStatus(response, status);
    assertThat(json(response).path("code").asString()).isEqualTo(code);
  }

  @Test
  void publishesDefinitionsAndAProfileWithImmutableVersions() throws Exception {
    String accuracyId = id("definitions/accuracy");
    String smokeId = id("definitions/smoke");
    String profileId = id("profiles/triage");
    String accuracy = measurement(accuracyId, "1.0");
    String smoke = smokeTest(smokeId, "1.0");
    String triage =
        profile(
            profileId,
            "1",
            accuracyRequirement("accuracy", pin(accuracyId, accuracy), "{\"dataset\":\"cases\"}")
                + ","
                + smokeRequirement("smoke", pin(smokeId, smoke)));

    // Two definitions, then the profile that pins them
    HttpResponse<byte[]> first = publish(PUBLISHER, "/v1/definitions", accuracy);
    assertStatus(first, 201);
    assertThat(json(first).path("definition").path("kind").asString()).isEqualTo("measurement");
    UploadE2EIT.assertStoredExactly(first, bytes(accuracy));
    HttpResponse<byte[]> second = publish(PUBLISHER, "/v1/definitions", smoke);
    assertStatus(second, 201);
    UploadE2EIT.assertStoredExactly(second, bytes(smoke));
    HttpResponse<byte[]> created = publish(PUBLISHER, "/v1/profiles", triage);
    assertStatus(created, 201);
    assertThat(json(created).path("artifactType").asString()).isEqualTo("profile");
    assertThat(json(created).path("mediaType").asString()).isEqualTo("application/json");
    assertThat(json(created).path("profile").path("version").asString()).isEqualTo("1");
    UploadE2EIT.assertStoredExactly(created, bytes(triage));

    // An identical re-publish changes nothing
    HttpResponse<byte[]> again = publish(PUBLISHER, "/v1/profiles", triage);
    assertStatus(again, 200);
    assertThat(json(again)).isEqualTo(json(created));

    // A profile pinning an unknown definition
    HttpResponse<byte[]> unknown =
        publish(
            PUBLISHER,
            "/v1/profiles",
            profile(
                profileId,
                "2",
                smokeRequirement("smoke", pin(smokeId, smokeTest(smokeId, "9.9")))));
    assertProblem(unknown, 422, "UNRESOLVED_DEFINITION");
    assertThat(json(unknown).at("/violations/0/pointer").asString())
        .isEqualTo("/requirements/0/statement/definition");

    // A requirement violating its definition's parameterSchema
    HttpResponse<byte[]> violation =
        publish(
            PUBLISHER,
            "/v1/profiles",
            profile(
                profileId,
                "2",
                accuracyRequirement("accuracy", pin(accuracyId, accuracy), "{\"rows\":1}")));
    assertProblem(violation, 422, "INVALID_PROFILE");
    assertThat(json(violation).at("/violations/0/code").asString()).isEqualTo("SCHEMA_VIOLATION");

    // A taken version, then a new version
    assertProblem(
        publish(PUBLISHER, "/v1/profiles", triage.replace("\"name\":\"Triage\"", "\"name\":\"T\"")),
        409,
        "VERSION_TAKEN");
    String triage2 = triage.replace("\"version\":\"1\"", "\"version\":\"2\"");
    HttpResponse<byte[]> newVersion = publish(PUBLISHER, "/v1/profiles", triage2);
    assertStatus(newVersion, 201);
    UploadE2EIT.assertStoredExactly(newVersion, bytes(triage2));

    // Another publisher's id
    assertProblem(
        publish(OTHER, "/v1/profiles", triage.replace("\"version\":\"1\"", "\"version\":\"3\"")),
        403,
        "ID_OWNED_BY_ANOTHER_PUBLISHER");

    // The versions list names each version
    JsonNode items =
        json(Api.get("/v1/artifacts?id=" + URLEncoder.encode(profileId, StandardCharsets.UTF_8)))
            .path("items");
    assertThat(items.valueStream().map(i -> i.path("version").asString()).toList())
        .containsExactlyInAnyOrder("1", "2");
  }
}
