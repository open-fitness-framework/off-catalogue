package org.openfitnessframework.off.catalogue.server.contract;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks HTTP responses against the OpenAPI document: the status is documented for the operation,
 * every required header is present and matches its schema, the content type is documented and a
 * JSON body matches its schema. Used by the server tests and the E2E tests (AC-26).
 */
public final class OpenApiContract {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private final JsonNode document;

  /**
   * Creates the contract.
   *
   * @param openApiJson the OpenAPI document as JSON (e.g. the body of {@code /openapi.json})
   */
  public OpenApiContract(byte[] openApiJson) {
    this.document = JSON.readTree(openApiJson);
  }

  /**
   * Validates one response.
   *
   * @param method HTTP method, e.g. {@code GET}
   * @param path the request path without query, e.g. {@code /artifacts/sha256/ab…}
   * @param status the response status
   * @param headers the response headers
   * @param body the response body (empty for HEAD)
   * @return the violations; empty if the response matches the document
   */
  public List<String> validate(
      String method, String path, int status, HttpHeaders headers, byte[] body) {
    List<String> errors = new ArrayList<>();
    Optional<JsonNode> pathItem = pathItem(path);
    if (pathItem.isEmpty()) {
      errors.add("path not documented: " + path);
      return errors;
    }
    JsonNode operation = pathItem.get().path(method.toLowerCase(Locale.ROOT));
    if (operation.isMissingNode()) {
      errors.add(method + " not documented for " + path);
      return errors;
    }
    JsonNode response = operation.path("responses").path(String.valueOf(status));
    if (response.isMissingNode()) {
      response = operation.path("responses").path("default");
    }
    if (response.isMissingNode()) {
      errors.add("status " + status + " not documented for " + method + " " + path);
      return errors;
    }
    response = deref(response);
    checkHeaders(response.path("headers"), headers, errors);
    checkContent(method, status, response.path("content"), headers, body, errors);
    return errors;
  }

  private Optional<JsonNode> pathItem(String path) {
    JsonNode paths = document.path("paths");
    if (paths.has(path)) {
      return Optional.of(paths.get(path));
    }
    for (Map.Entry<String, JsonNode> entry : paths.properties()) {
      String regex =
          "^" + Pattern.quote(entry.getKey()).replaceAll("\\{[^}]+}", "\\\\E[^/]+\\\\Q") + "$";
      if (Pattern.matches(regex, path)) {
        return Optional.of(entry.getValue());
      }
    }
    return Optional.empty();
  }

  private JsonNode deref(JsonNode node) {
    JsonNode current = node;
    for (int i = 0; i < 10 && current.has("$ref"); i++) {
      String ref = current.get("$ref").asString();
      current = document.at(ref.substring(1));
    }
    return current;
  }

  private void checkHeaders(JsonNode documented, HttpHeaders headers, List<String> errors) {
    for (Map.Entry<String, JsonNode> entry : documented.properties()) {
      String name = entry.getKey();
      JsonNode header = deref(entry.getValue());
      if (name.equalsIgnoreCase("Content-Type")) {
        continue; // described by "content"
      }
      Optional<String> value = headers.firstValue(name);
      if (value.isEmpty()) {
        if (header.path("required").asBoolean(false)) {
          errors.add("required header missing: " + name);
        }
        continue;
      }
      JsonNode schema = header.path("schema");
      JsonNode instance =
          "integer".equals(schema.path("type").asString(""))
              ? integerOrText(value.get())
              : JSON.getNodeFactory().stringNode(value.get());
      for (Error error : schema(schema).validate(instance)) {
        errors.add("header " + name + " = " + value.get() + ": " + error.getMessage());
      }
    }
  }

  private static JsonNode integerOrText(String value) {
    try {
      return JSON.getNodeFactory().numberNode(Long.parseLong(value.trim()));
    } catch (NumberFormatException e) {
      return JSON.getNodeFactory().stringNode(value);
    }
  }

  private void checkContent(
      String method,
      int status,
      JsonNode content,
      HttpHeaders headers,
      byte[] body,
      List<String> errors) {
    boolean noBody = "HEAD".equalsIgnoreCase(method) || status == 304 || status == 308;
    if (content.isMissingNode() || content.isEmpty()) {
      if (body.length > 0) {
        errors.add("undocumented body for status " + status);
      }
      return;
    }
    if (noBody) {
      if (body.length > 0) {
        errors.add("HEAD/304 response with a body");
      }
      return;
    }
    String contentType =
        headers.firstValue("Content-Type").map(OpenApiContract::mediaType).orElse(null);
    if (contentType == null) {
      errors.add("Content-Type missing");
      return;
    }
    String key = contentType;
    JsonNode media = content.path(key);
    if (media.isMissingNode()) {
      key = "*/*";
      media = content.path(key);
    }
    if (media.isMissingNode()) {
      errors.add("content type not documented: " + contentType);
      return;
    }
    if (key.endsWith("json") && media.has("schema")) {
      JsonNode instance;
      try {
        instance = JSON.readTree(new String(body, StandardCharsets.UTF_8));
      } catch (RuntimeException e) {
        errors.add("body is not JSON");
        return;
      }
      for (Error error : schema(media.get("schema")).validate(instance)) {
        errors.add("body: " + error.getMessage());
      }
    }
  }

  private static String mediaType(String header) {
    int semicolon = header.indexOf(';');
    return (semicolon < 0 ? header : header.substring(0, semicolon))
        .trim()
        .toLowerCase(Locale.ROOT);
  }

  /** A schema whose {@code #/components/…} references resolve inside the OpenAPI document. */
  private Schema schema(JsonNode schema) {
    ObjectNode wrapper = JSON.createObjectNode();
    wrapper.put("$schema", "https://json-schema.org/draft/2020-12/schema");
    wrapper.set("components", document.path("components"));
    Iterator<Map.Entry<String, JsonNode>> fields = schema.properties().iterator();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      wrapper.set(field.getKey(), field.getValue());
    }
    return REGISTRY.getSchema(wrapper);
  }

  /**
   * Formats violations for an assertion message.
   *
   * @param errors the violations
   * @return one per line, or null if there are none
   */
  public static @Nullable String describe(List<String> errors) {
    return errors.isEmpty() ? null : String.join("\n", errors);
  }
}
