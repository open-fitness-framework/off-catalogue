package org.openfitnessframework.off.catalogue.publication;

import java.nio.charset.StandardCharsets;
import org.openfitnessframework.off.catalogue.store.Sha256;

/** Small, valid OFF 0.3 documents for the publication tests. */
final class Documents {

  static final String UNIT = "http://qudt.org/vocab/unit/PERCENT";
  static final String ACCURACY = "https://example.org/definitions/accuracy";
  static final String SMOKE = "https://example.org/definitions/smoke-test";
  static final String PROFILE = "https://example.org/profiles/triage";
  static final String PURPOSE = "https://example.org/purposes/triage";

  private Documents() {}

  /** A measurement definition with one required string parameter {@code dataset}. */
  static String measurement(String id, String version) {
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
        + "\",\"range\":{\"minimum\":\"0\",\"maximum\":\"100\"}}";
  }

  /** A test definition with any parameters. */
  static String test(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"test\",\"name\":\"Smoke test\",\"assessedProperty\":\"starts\","
        + "\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Passes if the system starts.\",\"indeterminateCases\":[]}";
  }

  /** A definition whose parameterSchema refers to an external schema. */
  static String externalRef(String id) {
    return measurement(id, "1")
        .replace(
            "\"parameterSchema\":{\"type\":\"object\",",
            "\"parameterSchema\":{\"$ref\":\"https://example.org/schemas/other.json\","
                + "\"type\":\"object\",");
  }

  /** A pin of a definition document. */
  static String pin(String id, String document) {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + Sha256.of(bytes(document)).hex()
        + "\"}}";
  }

  /** A requirement on the measurement definition. */
  static String accuracyRequirement(String id, String pin, String parameters, String expected) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Accuracy high enough.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":"
        + parameters
        + "},\"condition\":{\"operator\":\"gte\",\"expected\":"
        + expected
        + "}}";
  }

  /** A requirement on the test definition. */
  static String smokeRequirement(String id, String pin) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Starts.\",\"statement\":{\"definition\":"
        + pin
        + ",\"parameters\":{}},\"condition\":{\"operator\":\"eq\",\"expected\":"
        + "{\"type\":\"boolean\",\"value\":true}}}";
  }

  static String decimal(String value) {
    return "{\"type\":\"decimal\",\"value\":\"" + value + "\",\"unit\":\"" + UNIT + "\"}";
  }

  /** A profile with the given requirements (a JSON array body without brackets). */
  static String profile(String id, String version, String requirements) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"name\":\"Triage\",\"purpose\":{\"id\":\""
        + PURPOSE
        + "\",\"description\":\"Triage of incoming cases.\"},\"requirements\":["
        + requirements
        + "]}";
  }

  static byte[] bytes(String document) {
    return document.getBytes(StandardCharsets.UTF_8);
  }
}
