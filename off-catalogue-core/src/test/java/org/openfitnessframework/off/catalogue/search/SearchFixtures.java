package org.openfitnessframework.off.catalogue.search;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * Documents for the search tests (PROJ-8): report payloads with a chosen subject and records,
 * test-kind definitions and profiles with requirements on them. Keys are generated at test time by
 * {@code TestReports}; nothing here is key material. Shared with the E2E tests through the core
 * test-jar.
 */
public final class SearchFixtures {

  private SearchFixtures() {}

  /** A method digest the payloads pin (any 64 hex characters). */
  private static final String METHOD_DIGEST =
      "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d";

  /**
   * A subject binding.
   *
   * @param assetId the {@code assetId}
   * @param representationId the {@code representationId}
   * @param snapshotId the {@code snapshotId}
   * @param digestKind {@code content} or {@code manifest}
   * @param digest the sha-256 value (64 lowercase hex)
   */
  public record Subject(
      String assetId,
      String representationId,
      String snapshotId,
      String digestKind,
      String digest) {

    /**
     * A subject whose ids derive from a snapshot name.
     *
     * @param base the asset URI
     * @param snapshot the snapshot name
     * @return the subject
     */
    public static Subject of(String base, String snapshot) {
      return new Subject(
          base,
          base + "/geopackage",
          base + "/snapshots/" + snapshot,
          "content",
          Sha256.of(snapshot.getBytes(StandardCharsets.UTF_8)).hex());
    }
  }

  /**
   * A test-kind assertion definition that accepts any parameters object.
   *
   * @param id the definition id
   * @param version the version
   * @return the JSON document
   */
  public static String definition(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"test\",\"name\":\"Check "
        + version
        + "\",\"assessedProperty\":\"conformity\",\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Passes if the data conforms.\",\"indeterminateCases\":[]}";
  }

  /**
   * A measurement assertion definition that accepts any parameters object.
   *
   * @param id the definition id
   * @param version the version
   * @return the JSON document
   */
  public static String measurementDefinition(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"measurement\",\"name\":\"Measure "
        + version
        + "\",\"assessedProperty\":\"accuracy\",\"parameterSchema\":{\"type\":\"object\"},"
        + "\"interpretation\":\"Share of correct answers.\",\"indeterminateCases\":[],"
        + "\"valueType\":\"decimal\",\"unit\":\"http://qudt.org/vocab/unit/PERCENT\"}";
  }

  /**
   * The digest of a document.
   *
   * @param document the JSON document
   * @return 64 lowercase hex characters
   */
  public static String digest(String document) {
    return Sha256.of(document.getBytes(StandardCharsets.UTF_8)).hex();
  }

  /**
   * A test record.
   *
   * @param id the record id
   * @param definitionId the pinned definition id
   * @param definitionDigest the pinned definition digest
   * @param parameters the parameters object as JSON
   * @param outcome e.g. {@code earl:passed} or {@code earl:failed}
   * @return the record as JSON
   */
  public static String record(
      String id, String definitionId, String definitionDigest, String parameters, String outcome) {
    return "{\"id\":\""
        + id
        + "\",\"kind\":\"test\",\"definition\":{\"id\":\""
        + definitionId
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + definitionDigest
        + "\"}},\"parameters\":"
        + parameters
        + ",\"result\":{\"outcome\":\""
        + outcome
        + "\"},\"evidence\":[\"log\"],\"limitations\":[]}";
  }

  /**
   * A credential payload off-core accepts.
   *
   * @param issuer the {@code issuer}
   * @param id the credential {@code id}
   * @param subject the subject binding
   * @param records the records as JSON (at least one)
   * @return the payload bytes
   */
  public static byte[] payload(String issuer, String id, Subject subject, List<String> records) {
    return ("{\"@context\":[\"https://www.w3.org/ns/credentials/v2\",{\"OffFitnessReportCredential\":"
            + "\"https://www.open-fitness-framework.org/spec/0.3/FitnessReportCredential\","
            + "\"OffAssetSnapshot\":\"https://www.open-fitness-framework.org/spec/0.3/AssetSnapshot\","
            + "\"offReport\":{\"@id\":\"https://www.open-fitness-framework.org/spec/0.3/report\","
            + "\"@type\":\"@json\"}}],"
            + "\"id\":\""
            + id
            + "\",\"type\":[\"VerifiableCredential\",\"OffFitnessReportCredential\"],"
            + "\"issuer\":\""
            + issuer
            + "\",\"validFrom\":\"2026-11-02T10:00:00Z\",\"validUntil\":\"2027-11-02T10:00:00Z\","
            + "\"credentialSubject\":{\"id\":\""
            + subject.snapshotId()
            + "\",\"type\":\"OffAssetSnapshot\",\"offReport\":{\"specVersion\":\"0.3-draft\","
            + "\"subject\":{\"assetId\":\""
            + subject.assetId()
            + "\",\"representationId\":\""
            + subject.representationId()
            + "\",\"snapshotId\":\""
            + subject.snapshotId()
            + "\",\"digestKind\":\""
            + subject.digestKind()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + subject.digest()
            + "\"}},\"scope\":{\"kind\":\"whole\"},\"coverage\":{\"kind\":\"complete\"},"
            + "\"issuedAt\":\"2026-11-02T10:00:00Z\","
            + "\"assessment\":{\"id\":\"https://validator.example/runs/8812\",\"operator\":\""
            + issuer
            + "\",\"mode\":\"earl:automatic\",\"method\":{\"id\":"
            + "\"https://validator.example/methods/check/3\",\"digest\":{\"algorithm\":\"sha-256\","
            + "\"value\":\""
            + METHOD_DIGEST
            + "\"}},\"endedAt\":\"2026-11-02T09:58:12Z\","
            + "\"tools\":[{\"id\":\"https://tools.example.org/validate\",\"version\":\"4.2.1\"}]},"
            + "\"assertions\":["
            + String.join(",", records)
            + "],\"evidence\":[{\"id\":\"log\",\"resource\":{\"id\":"
            + "\"https://validator.example/runs/8812/log.json\",\"digest\":{\"algorithm\":"
            + "\"sha-256\",\"value\":\""
            + METHOD_DIGEST
            + "\"}},\"href\":\"https://validator.example/runs/8812/log.json\","
            + "\"mediaType\":\"application/json\",\"role\":\"log\"}]}}}")
        .getBytes(StandardCharsets.UTF_8);
  }

  /**
   * A requirement on a test-kind definition: the record must pass.
   *
   * @param id the requirement id
   * @param definitionId the pinned definition id
   * @param definitionDigest the pinned definition digest
   * @param parameters the parameters object as JSON
   * @return the requirement as JSON
   */
  public static String requirement(
      String id, String definitionId, String definitionDigest, String parameters) {
    return "{\"id\":\""
        + id
        + "\",\"description\":\"Passes.\",\"statement\":{\"definition\":{\"id\":\""
        + definitionId
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + definitionDigest
        + "\"}},\"parameters\":"
        + parameters
        + "},\"condition\":{\"operator\":\"eq\",\"expected\":"
        + "{\"type\":\"boolean\",\"value\":true}}}";
  }

  /**
   * A profile.
   *
   * @param id the profile id
   * @param version the version
   * @param purpose the {@code purpose.id}
   * @param requirements the requirements as JSON (at least one)
   * @return the JSON document
   */
  public static String profile(
      String id, String version, String purpose, List<String> requirements) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"name\":\"Profile "
        + version
        + "\",\"purpose\":{\"id\":\""
        + purpose
        + "\",\"description\":\"A purpose.\"},\"requirements\":["
        + String.join(",", requirements)
        + "]}";
  }
}
