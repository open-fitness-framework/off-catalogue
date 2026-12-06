package org.openfitnessframework.off.catalogue.ingest;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Signed test reports (PROJ-7): ES256 issuer keys generated at test time (never committed), their
 * JWKS, a credential payload after the OFF 0.3 appendix A example, and compact JWS built with the
 * JDK. Shared with the E2E tests through the core test-jar.
 */
public final class TestReports {

  private TestReports() {}

  /** An issuer key generated now: P-256 key pair and its {@code kid}. */
  public record IssuerKey(String kid, KeyPair pair) {

    /** The public JWK of the key, with {@code kid}, as JSON. */
    public String jwk() {
      ECPublicKey key = (ECPublicKey) pair.getPublic();
      return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"kid\":\""
          + kid
          + "\",\"x\":\""
          + coordinate(key.getW().getAffineX())
          + "\",\"y\":\""
          + coordinate(key.getW().getAffineY())
          + "\"}";
    }
  }

  /**
   * Generates a P-256 key pair.
   *
   * @param kid the key id, an HTTPS URI (off-core requires one)
   * @return the key
   */
  public static IssuerKey generate(String kid) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return new IssuerKey(kid, generator.generateKeyPair());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * A JWKS document.
   *
   * @param jwks the JWK objects as JSON
   * @return {@code {"keys":[...]}}
   */
  public static byte[] jwks(List<String> jwks) {
    return ("{\"keys\":[" + String.join(",", jwks) + "]}").getBytes(StandardCharsets.UTF_8);
  }

  /**
   * A JWKS of issuer keys.
   *
   * @param keys the keys
   * @return the document
   */
  public static byte[] jwksOf(IssuerKey... keys) {
    return jwks(Arrays.stream(keys).map(IssuerKey::jwk).toList());
  }

  /**
   * A credential payload that off-core accepts.
   *
   * @param issuer the {@code issuer}
   * @param id the credential {@code id}
   * @param variant a value that makes the payload differ (the subject's digest)
   * @return the JSON bytes
   */
  public static byte[] payload(String issuer, String id, int variant) {
    String digest = HexFormat.of().formatHex(sha256("variant " + variant));
    return PAYLOAD
        .replace("$ISSUER", issuer)
        .replace("$ID", id)
        .replace("$SUBJECT_DIGEST", digest)
        .replace("$DIGEST", "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d")
        .getBytes(StandardCharsets.UTF_8);
  }

  /**
   * A compact JWS with the OFF header and an ES256 signature.
   *
   * @param key the signing key; its {@code kid} goes into the header
   * @param payload the payload bytes
   * @return the JWS as ASCII bytes
   */
  public static byte[] sign(IssuerKey key, byte[] payload) {
    return sign(key, key.kid(), payload);
  }

  /**
   * A compact JWS with the OFF header, any {@code kid} and an ES256 signature.
   *
   * @param key the signing key
   * @param kid the {@code kid} of the header
   * @param payload the payload bytes
   * @return the JWS as ASCII bytes
   */
  public static byte[] sign(IssuerKey key, String kid, byte[] payload) {
    String header = "{\"alg\":\"ES256\",\"typ\":\"vc+jwt\",\"cty\":\"vc\",\"kid\":\"" + kid + "\"}";
    String input = b64(header.getBytes(StandardCharsets.UTF_8)) + "." + b64(payload);
    try {
      Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
      signature.initSign(key.pair().getPrivate());
      signature.update(input.getBytes(StandardCharsets.US_ASCII));
      return (input + "." + b64(signature.sign())).getBytes(StandardCharsets.US_ASCII);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * A JWS with an {@code RS256} header (EC-2); the signature is never checked.
   *
   * @param kid the {@code kid}
   * @param payload the payload bytes
   * @return the JWS
   */
  public static byte[] rs256(String kid, byte[] payload) {
    String header = "{\"alg\":\"RS256\",\"typ\":\"vc+jwt\",\"cty\":\"vc\",\"kid\":\"" + kid + "\"}";
    return (b64(header.getBytes(StandardCharsets.UTF_8))
            + "."
            + b64(payload)
            + "."
            + b64(new byte[256]))
        .getBytes(StandardCharsets.US_ASCII);
  }

  /** Base64url without padding. */
  public static String b64(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static String coordinate(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
    return b64(fixed);
  }

  private static byte[] sha256(String text) {
    try {
      return java.security.MessageDigest.getInstance("SHA-256")
          .digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final String PAYLOAD =
      """
      {"@context":["https://www.w3.org/ns/credentials/v2",{"OffFitnessReportCredential":\
      "https://www.open-fitness-framework.org/spec/0.3/FitnessReportCredential",\
      "OffAssetSnapshot":"https://www.open-fitness-framework.org/spec/0.3/AssetSnapshot",\
      "offReport":{"@id":"https://www.open-fitness-framework.org/spec/0.3/report","@type":"@json"}}],\
      "id":"$ID","type":["VerifiableCredential","OffFitnessReportCredential"],\
      "issuer":"$ISSUER","validFrom":"2026-11-02T10:00:00Z","validUntil":"2027-11-02T10:00:00Z",\
      "credentialSubject":{"id":"https://data.city.example/buildings/snapshots/2026-11-01",\
      "type":"OffAssetSnapshot","offReport":{"specVersion":"0.3-draft",\
      "subject":{"assetId":"https://data.city.example/buildings",\
      "representationId":"https://data.city.example/buildings/geopackage",\
      "snapshotId":"https://data.city.example/buildings/snapshots/2026-11-01",\
      "digestKind":"content","digest":{"algorithm":"sha-256","value":"$SUBJECT_DIGEST"}},\
      "scope":{"kind":"whole"},"coverage":{"kind":"complete"},"issuedAt":"2026-11-02T10:00:00Z",\
      "assessment":{"id":"https://validator.example/runs/8812","operator":"$ISSUER",\
      "mode":"earl:automatic","method":{"id":"https://validator.example/methods/buildings-check/3",\
      "digest":{"algorithm":"sha-256","value":"$DIGEST"}},"endedAt":"2026-11-02T09:58:12Z",\
      "tools":[{"id":"https://tools.example.org/geovalidate","version":"4.2.1"}]},\
      "assertions":[{"id":"conformity","kind":"test","definition":{\
      "id":"https://defs.example.org/off/schema-conformity/1.0",\
      "digest":{"algorithm":"sha-256","value":"$DIGEST"}},\
      "parameters":{"schema":{"id":"https://schemas.example.org/buildings/2.1",\
      "digest":{"algorithm":"sha-256","value":"$DIGEST"}}},\
      "result":{"outcome":"earl:passed"},"evidence":["log"],"limitations":[]}],\
      "evidence":[{"id":"log","resource":{"id":"https://validator.example/runs/8812/log.json",\
      "digest":{"algorithm":"sha-256","value":"$DIGEST"}},\
      "href":"https://validator.example/runs/8812/log.json","mediaType":"application/json",\
      "role":"log"}]}}}\
      """;
}
