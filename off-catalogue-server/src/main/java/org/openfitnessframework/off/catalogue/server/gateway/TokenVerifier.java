package org.openfitnessframework.off.catalogue.server.gateway;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.jwks.Base64Url;
import org.openfitnessframework.off.catalogue.jwks.JwkSet;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a gateway token (compact JWS) with the JDK's crypto and strict parsers. The checks run in
 * a fixed order and stop at the first failure: structure, header ({@code crit}, {@code jku}, {@code
 * jwk}, {@code x5u}, {@code x5c} refused; {@code alg} ES256 or RS256; {@code kid}), key lookup,
 * signature, {@code iss}, {@code aud}, {@code exp}, {@code nbf} (60 s tolerance) and {@code sub}.
 * Only the claims {@code iss}, {@code aud}, {@code exp}, {@code nbf}, {@code sub}, the role claim
 * and the label claim are read.
 */
public final class TokenVerifier {

  /** Tolerance for {@code exp} and {@code nbf}, in seconds. */
  public static final long CLOCK_SKEW_SECONDS = 60;

  /** Lookup of the gateway's keys. */
  @FunctionalInterface
  public interface Keys {
    /**
     * Finds the keys for a token.
     *
     * @param kid the token's key id
     * @param alg {@code ES256} or {@code RS256}
     * @return the lookup result
     */
    JwksCache.Lookup find(String kid, String alg);
  }

  private static final Logger LOG = LoggerFactory.getLogger(TokenVerifier.class);

  private static final Set<String> FORBIDDEN_HEADERS = Set.of("crit", "jku", "jwk", "x5u", "x5c");

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private final GatewaySettings settings;
  private final Keys keys;

  /**
   * Creates the verifier.
   *
   * @param settings issuer, audience, role and label claims
   * @param keys the gateway's keys
   */
  public TokenVerifier(GatewaySettings settings, Keys keys) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.keys = Objects.requireNonNull(keys, "keys");
  }

  /**
   * Checks a token.
   *
   * @param token the compact JWS from the {@code Authorization} header
   * @param now the current time
   * @return the caller
   * @throws TokenRejectedException if any check fails
   * @throws JwksUnavailableException if there is no usable copy of the gateway JWKS
   */
  public Caller verify(String token, Instant now)
      throws TokenRejectedException, JwksUnavailableException {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      throw new TokenRejectedException("malformed");
    }
    JsonNode header = object(parts[0]);
    for (String name : FORBIDDEN_HEADERS) {
      if (header.has(name)) {
        throw new TokenRejectedException("forbidden_header");
      }
    }
    String algValue = string(header, "alg");
    String alg;
    if (JwkSet.ES256.equals(algValue)) {
      alg = JwkSet.ES256;
    } else if (JwkSet.RS256.equals(algValue)) {
      alg = JwkSet.RS256;
    } else {
      throw new TokenRejectedException("alg");
    }
    String kid = string(header, "kid");
    if (kid == null || kid.isEmpty()) {
      throw new TokenRejectedException("kid");
    }
    JsonNode claims = object(parts[1]);
    byte[] signature =
        Base64Url.decode(parts[2]).orElseThrow(() -> new TokenRejectedException("malformed"));

    JwksCache.Lookup lookup = keys.find(kid, alg);
    switch (lookup.status()) {
      case UNAVAILABLE -> throw new JwksUnavailableException();
      case UNKNOWN_KID -> throw new TokenRejectedException("kid_unknown");
      case FOUND -> {}
    }
    byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
    if (!verifies(alg, lookup.keys(), signingInput, signature)) {
      throw new TokenRejectedException("signature");
    }

    if (!settings.issuer().equals(string(claims, "iss"))) {
      throw new TokenRejectedException("iss");
    }
    if (!matches(claims.get("aud"), settings.audience())) {
      throw new TokenRejectedException("aud");
    }
    double seconds = now.getEpochSecond() + now.getNano() / 1e9;
    JsonNode exp = claims.get("exp");
    if (exp == null || !exp.isNumber() || seconds >= exp.asDouble() + CLOCK_SKEW_SECONDS) {
      throw new TokenRejectedException("exp");
    }
    JsonNode nbf = claims.get("nbf");
    if (nbf != null && (!nbf.isNumber() || seconds < nbf.asDouble() - CLOCK_SKEW_SECONDS)) {
      throw new TokenRejectedException("nbf");
    }
    String sub = string(claims, "sub");
    if (sub == null || !Publisher.isValidSub(sub)) {
      throw new TokenRejectedException("sub");
    }
    boolean publisher = matches(claims.get(settings.roleClaim()), settings.roleValue());
    return new Caller(sub, publisher, label(claims));
  }

  private @Nullable String label(JsonNode claims) {
    String claim = settings.labelClaim();
    if (claim == null) {
      return null;
    }
    JsonNode value = claims.get(claim);
    if (value == null) {
      return null;
    }
    if (value.isString() && Publisher.isValidLabel(value.asString())) {
      return value.asString();
    }
    // Never the value
    LOG.atInfo().setMessage("gateway.label_invalid").addKeyValue("claim", claim).log();
    return null;
  }

  private static JsonNode object(String part) throws TokenRejectedException {
    byte[] bytes =
        Base64Url.decode(part).orElseThrow(() -> new TokenRejectedException("malformed"));
    JsonNode node;
    try {
      node = JSON.readTree(bytes);
    } catch (JacksonException e) {
      throw new TokenRejectedException("malformed");
    }
    if (node == null || !node.isObject()) {
      throw new TokenRejectedException("malformed");
    }
    return node;
  }

  private static @Nullable String string(JsonNode node, String name) {
    JsonNode value = node.get(name);
    return value != null && value.isString() ? value.asString() : null;
  }

  /** A string equal to the value, or an array containing it as a string. */
  private static boolean matches(@Nullable JsonNode claim, String value) {
    if (claim == null) {
      return false;
    }
    if (claim.isString()) {
      return claim.asString().equals(value);
    }
    if (claim.isArray()) {
      for (JsonNode element : claim) {
        if (element.isString() && element.asString().equals(value)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean verifies(
      String alg, List<PublicKey> candidates, byte[] signingInput, byte[] signature) {
    for (PublicKey key : candidates) {
      Optional<Signature> verifier = verifier(alg, key, signature);
      if (verifier.isEmpty()) {
        continue;
      }
      try {
        Signature s = verifier.get();
        s.initVerify(key);
        s.update(signingInput);
        if (s.verify(signature)) {
          return true;
        }
      } catch (GeneralSecurityException e) {
        // a malformed signature is a failed check
      }
    }
    return false;
  }

  private static Optional<Signature> verifier(String alg, PublicKey key, byte[] signature) {
    try {
      if (JwkSet.ES256.equals(alg)) {
        // JWS ES256 signatures are R || S, 32 bytes each
        return signature.length == 64
            ? Optional.of(Signature.getInstance("SHA256withECDSAinP1363Format"))
            : Optional.empty();
      }
      if (key instanceof RSAPublicKey rsa
          && rsa.getModulus().bitLength() >= JwkSet.MIN_RSA_BITS
          && signature.length == (rsa.getModulus().bitLength() + 7) / 8) {
        return Optional.of(Signature.getInstance("SHA256withRSA"));
      }
      return Optional.empty();
    } catch (GeneralSecurityException e) {
      return Optional.empty();
    }
  }
}
