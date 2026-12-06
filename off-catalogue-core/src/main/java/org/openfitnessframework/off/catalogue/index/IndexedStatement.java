package org.openfitnessframework.off.catalogue.index;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * A statement as the index keeps it: the definition {@code ArtifactRef} and the parameters written
 * with off-core's JCS, with the fixed-length keys the search compares. Two statements have the same
 * {@link #statementKey()} exactly when off-core's evaluation matches them (OFF §10.3): equal
 * definition id, digest algorithm and digest value, and {@code Jcs.parametersEqual} parameters.
 *
 * @param definitionId the definition id
 * @param algorithm the digest algorithm of the definition
 * @param digest the digest value of the definition
 * @param parameters the JCS text of the parameters
 */
public record IndexedStatement(
    String definitionId, String algorithm, String digest, String parameters) {

  /** Checks the members. */
  public IndexedStatement {
    Objects.requireNonNull(definitionId, "definitionId");
    Objects.requireNonNull(algorithm, "algorithm");
    Objects.requireNonNull(digest, "digest");
    Objects.requireNonNull(parameters, "parameters");
  }

  /**
   * The statement of a definition and parameters.
   *
   * @param definition the definition ArtifactRef
   * @param parameters the parameters object
   * @return the statement, or empty if off-core cannot write the parameters as JCS
   */
  public static Optional<IndexedStatement> of(ArtifactRef definition, JsonObject parameters) {
    Optional<String> jcs = jcs(parameters);
    return jcs.map(text ->
        new IndexedStatement(
            definition.id(), definition.digest().algorithm(), definition.digest().value(), text));
  }

  /**
   * The JCS text of a parameters object, written by off-core.
   *
   * @param parameters the parameters
   * @return the text, or empty if off-core cannot canonicalise it
   */
  public static Optional<String> jcs(JsonObject parameters) {
    Validation<byte[]> canonical = Jcs.write(parameters);
    if (!canonical.isValid()) {
      return Optional.empty();
    }
    return Optional.of(new String(canonical.value(), StandardCharsets.UTF_8));
  }

  /**
   * The key of the whole statement: definition id, algorithm, digest and JCS parameters.
   *
   * @return 64 lowercase hex characters
   */
  public String statementKey() {
    return key(definitionId, algorithm, digest, parameters);
  }

  /**
   * The key of the definition ArtifactRef: definition id, algorithm and digest.
   *
   * @return 64 lowercase hex characters
   */
  public String refKey() {
    return refKey(definitionId, algorithm, digest);
  }

  /**
   * The key of the definition id.
   *
   * @return 64 lowercase hex characters
   */
  public String definitionKey() {
    return key(definitionId);
  }

  /**
   * The key of the parameters.
   *
   * @return 64 lowercase hex characters
   */
  public String parametersKey() {
    return key(parameters);
  }

  /**
   * The key of an ArtifactRef.
   *
   * @param id the definition id
   * @param algorithm the digest algorithm
   * @param digest the digest value
   * @return 64 lowercase hex characters
   */
  public static String refKey(String id, String algorithm, String digest) {
    return key(id, algorithm, digest);
  }

  /**
   * The key of a value of any length, or of several values separated by NUL characters: SHA-256
   * (hex) of their UTF-8 bytes.
   *
   * @param parts the values
   * @return 64 lowercase hex characters
   */
  public static String key(String... parts) {
    MessageDigest md = Sha256.newMessageDigest();
    for (int i = 0; i < parts.length; i++) {
      if (i > 0) {
        md.update((byte) 0);
      }
      md.update(parts[i].getBytes(StandardCharsets.UTF_8));
    }
    return HexFormat.of().formatHex(md.digest());
  }
}
