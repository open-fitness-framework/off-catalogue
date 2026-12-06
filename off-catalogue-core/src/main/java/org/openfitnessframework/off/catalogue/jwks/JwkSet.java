package org.openfitnessframework.off.catalogue.jwks;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A parsed JSON Web Key Set (RFC 7517) with the keys the catalogue uses: public EC keys on P-256
 * (for {@code ES256}) and public RSA keys of at least 2048 bits (for {@code RS256}). Other keys are
 * skipped. A document that is not a JSON object with a {@code keys} array of objects, or that has a
 * key with private members, is refused as a whole.
 */
public final class JwkSet {

  /** {@code ES256}: ECDSA on P-256 with SHA-256. */
  public static final String ES256 = "ES256";

  /** {@code RS256}: RSASSA-PKCS1-v1_5 with SHA-256. */
  public static final String RS256 = "RS256";

  /** The smallest RSA modulus used. */
  public static final int MIN_RSA_BITS = 2048;

  private static final Set<String> PRIVATE_MEMBERS =
      Set.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private static final ECParameterSpec P256 = p256();

  /**
   * A key that can be used.
   *
   * @param kid its key id
   * @param alg {@link #ES256} or {@link #RS256}
   * @param key the public key
   */
  public record Key(String kid, String alg, PublicKey key) {}

  private final List<Key> keys;

  private JwkSet(List<Key> keys) {
    this.keys = List.copyOf(keys);
  }

  /**
   * Parses a JWKS.
   *
   * @param json the document
   * @return the usable keys
   * @throws InvalidJwksException if the document is refused as a whole
   */
  public static JwkSet parse(byte[] json) throws InvalidJwksException {
    return parse(json, false);
  }

  /**
   * Parses a JWKS, optionally refusing a document in which two keys share a {@code kid} (issuer
   * JWKS, PROJ-7: the key for a {@code kid} must be unambiguous).
   *
   * @param json the document
   * @param uniqueKids whether two keys with the same {@code kid} refuse the document
   * @return the usable keys
   * @throws InvalidJwksException if the document is refused as a whole
   */
  public static JwkSet parse(byte[] json, boolean uniqueKids) throws InvalidJwksException {
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JacksonException e) {
      throw new InvalidJwksException("not strict JSON");
    }
    if (root == null || !root.isObject()) {
      throw new InvalidJwksException("not a JSON object");
    }
    JsonNode keyArray = root.get("keys");
    if (keyArray == null || !keyArray.isArray()) {
      throw new InvalidJwksException("no keys array");
    }
    List<Key> usable = new ArrayList<>();
    Set<String> kids = new HashSet<>();
    for (JsonNode jwk : keyArray) {
      if (!jwk.isObject()) {
        throw new InvalidJwksException("a key is not a JSON object");
      }
      String kid = text(jwk, "kid");
      if (uniqueKids && kid != null && !kids.add(kid)) {
        throw new InvalidJwksException("two keys with the same kid");
      }
      for (String member : PRIVATE_MEMBERS) {
        if (jwk.has(member)) {
          throw new InvalidJwksException("private key member");
        }
      }
      key(jwk).ifPresent(usable::add);
    }
    return new JwkSet(usable);
  }

  private static Optional<Key> key(JsonNode jwk) {
    String kid = text(jwk, "kid");
    String kty = text(jwk, "kty");
    if (kid == null || kid.isEmpty() || kty == null) {
      return Optional.empty();
    }
    String use = text(jwk, "use");
    if (jwk.has("use") && !"sig".equals(use)) {
      return Optional.empty();
    }
    JsonNode ops = jwk.get("key_ops");
    if (ops != null && !(ops.isArray() && containsText(ops, "verify"))) {
      return Optional.empty();
    }
    Optional<Key> key =
        switch (kty) {
          case "EC" -> ecKey(jwk, kid);
          case "RSA" -> rsaKey(jwk, kid);
          default -> Optional.empty();
        };
    if (jwk.has("alg")) {
      String alg = text(jwk, "alg");
      return key.filter(k -> k.alg().equals(alg));
    }
    return key;
  }

  private static Optional<Key> ecKey(JsonNode jwk, String kid) {
    if (!"P-256".equals(text(jwk, "crv"))) {
      return Optional.empty();
    }
    Optional<byte[]> x = bytes(jwk, "x");
    Optional<byte[]> y = bytes(jwk, "y");
    if (x.isEmpty() || y.isEmpty() || x.get().length != 32 || y.get().length != 32) {
      return Optional.empty();
    }
    BigInteger bx = new BigInteger(1, x.get());
    BigInteger by = new BigInteger(1, y.get());
    if (!onCurve(bx, by)) {
      return Optional.empty();
    }
    try {
      PublicKey key =
          KeyFactory.getInstance("EC")
              .generatePublic(new ECPublicKeySpec(new ECPoint(bx, by), P256));
      return Optional.of(new Key(kid, ES256, key));
    } catch (GeneralSecurityException e) {
      return Optional.empty();
    }
  }

  private static boolean onCurve(BigInteger x, BigInteger y) {
    EllipticCurve curve = P256.getCurve();
    BigInteger p = ((java.security.spec.ECFieldFp) curve.getField()).getP();
    if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
      return false;
    }
    BigInteger left = y.multiply(y).mod(p);
    BigInteger right = x.pow(3).add(curve.getA().multiply(x)).add(curve.getB()).mod(p);
    return left.equals(right);
  }

  private static Optional<Key> rsaKey(JsonNode jwk, String kid) {
    Optional<byte[]> n = bytes(jwk, "n");
    Optional<byte[]> e = bytes(jwk, "e");
    if (n.isEmpty() || e.isEmpty()) {
      return Optional.empty();
    }
    BigInteger modulus = new BigInteger(1, n.get());
    BigInteger exponent = new BigInteger(1, e.get());
    if (modulus.bitLength() < MIN_RSA_BITS
        || exponent.compareTo(BigInteger.ONE) <= 0
        || !exponent.testBit(0)) {
      return Optional.empty();
    }
    try {
      PublicKey key =
          KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
      return Optional.of(new Key(kid, RS256, key));
    } catch (GeneralSecurityException ex) {
      return Optional.empty();
    }
  }

  private static @Nullable String text(JsonNode node, String name) {
    JsonNode value = node.get(name);
    return value != null && value.isString() ? value.asString() : null;
  }

  private static boolean containsText(JsonNode array, String value) {
    for (JsonNode element : array) {
      if (element.isString() && element.asString().equals(value)) {
        return true;
      }
    }
    return false;
  }

  private static Optional<byte[]> bytes(JsonNode node, String name) {
    String value = text(node, name);
    return value == null ? Optional.empty() : Base64Url.decode(value);
  }

  private static ECParameterSpec p256() {
    try {
      AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
      parameters.init(new ECGenParameterSpec("secp256r1"));
      return parameters.getParameterSpec(ECParameterSpec.class);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("The JDK has no P-256 support.", e);
    }
  }

  /**
   * The keys with a key id for an algorithm.
   *
   * @param kid the key id, compared exactly
   * @param alg {@link #ES256} or {@link #RS256}
   * @return the matching public keys (usually one)
   */
  public List<PublicKey> find(String kid, String alg) {
    return keys.stream()
        .filter(k -> k.kid().equals(kid) && k.alg().equals(alg))
        .map(Key::key)
        .toList();
  }

  /**
   * Whether any usable key has this key id.
   *
   * @param kid the key id
   * @return true if the set knows the kid
   */
  public boolean hasKid(String kid) {
    return keys.stream().anyMatch(k -> k.kid().equals(kid));
  }

  /**
   * The usable keys.
   *
   * @return all of them
   */
  public List<Key> keys() {
    return keys;
  }
}
