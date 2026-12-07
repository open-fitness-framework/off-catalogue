package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OpenApiDocumentTest {

  /** Validates a document against the official OpenAPI 3.1 schema (a test resource). */
  static List<Error> validateAgainstOpenApi31(String json) throws IOException {
    String schemaJson;
    try (InputStream in =
        Objects.requireNonNull(
            OpenApiDocumentTest.class.getResourceAsStream(
                "/oas/openapi-3.1-schema-2022-10-07.json"))) {
      schemaJson = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(schemaJson, InputFormat.JSON);
    return schema.validate(json, InputFormat.JSON);
  }

  @Test
  void isAValidOpenApi31Document() throws IOException {
    String json = new String(OpenApiDocument.load().json(), StandardCharsets.UTF_8);

    assertThat(validateAgainstOpenApi31(json)).isEmpty();
    JsonNode tree = JsonMapper.builder().build().readTree(json);
    assertThat(tree.get("openapi").asString()).startsWith("3.1.");
    assertThat(tree.get("paths").propertyNames())
        .containsExactlyInAnyOrder(
            "/livez",
            "/readyz",
            "/health",
            "/openapi.json",
            "/artifacts/sha256/{hex}",
            "/v1/artifacts/resolve",
            "/v1/artifacts/sha256/{hex}",
            "/v1/artifacts/sha256/{hex}/withdrawal",
            "/v1/reports",
            "/v1/reports/search",
            "/v1/artifacts",
            "/v1/issuers",
            "/v1/definitions",
            "/dcat",
            "/v1/profiles",
            "/v1/publisher");
  }

  @Test
  void documentsEveryProblemCode() {
    JsonNode tree = JsonMapper.builder().build().readTree(OpenApiDocument.load().json());
    JsonNode codes = tree.at("/components/schemas/Problem/properties/code/enum");
    assertThat(codes.valueStream().map(JsonNode::asString).toList())
        .containsExactlyInAnyOrder(
            java.util.Arrays.stream(ProblemCode.values()).map(Enum::name).toArray(String[]::new));
  }

  @Test
  void describesTheBearerSchemeOnlyOnThePublisherAndUploadEndpoints() {
    JsonNode tree = JsonMapper.builder().build().readTree(OpenApiDocument.load().json());
    assertThat(tree.at("/components/securitySchemes/gatewayToken/scheme").asString())
        .isEqualTo("bearer");
    assertThat(tree.has("security")).isFalse();
    assertThat(tree.at("/paths/~1v1~1publisher/get/security/0").has("gatewayToken")).isTrue();
    assertThat(tree.at("/paths/~1v1~1artifacts/get").has("security")).isFalse();
    assertThat(tree.at("/paths/~1v1~1artifacts/post/security/0").has("gatewayToken")).isTrue();
    assertThat(tree.at("/paths/~1v1~1definitions/post/security/0").has("gatewayToken")).isTrue();
    assertThat(tree.at("/paths/~1v1~1profiles/post/security/0").has("gatewayToken")).isTrue();
    // PROJ-12: withdrawal and reinstatement need the gateway token
    String withdrawal = "/paths/~1v1~1artifacts~1sha256~1{hex}~1withdrawal";
    assertThat(tree.at(withdrawal + "/put/security/0").has("gatewayToken")).isTrue();
    assertThat(tree.at(withdrawal + "/delete/security/0").has("gatewayToken")).isTrue();
    // /health has its own token, not the gateway's
    assertThat(tree.at("/components/securitySchemes/healthToken/scheme").asString())
        .isEqualTo("bearer");
    assertThat(tree.at("/paths/~1health/get/security/0").has("healthToken")).isTrue();
    assertThat(tree.at("/paths/~1readyz/get").has("security")).isFalse();
    // PROJ-8: the searches are public reads, also the POST
    assertThat(tree.at("/paths/~1v1~1reports/get").has("security")).isFalse();
    assertThat(tree.at("/paths/~1v1~1reports~1search/post").has("security")).isFalse();
    assertThat(tree.at("/paths/~1v1~1profiles/get").has("security")).isFalse();
  }

  @Test
  void detectsAnInvalidDocument() throws IOException {
    assertThat(validateAgainstOpenApi31("{\"openapi\":\"3.0.3\",\"info\":{}}")).isNotEmpty();
  }

  @Test
  void returnsACopy() {
    OpenApiDocument document = OpenApiDocument.load();
    byte[] first = document.json();
    first[0] = 'x';
    assertThat(document.json()[0]).isEqualTo((byte) '{');
  }
}
