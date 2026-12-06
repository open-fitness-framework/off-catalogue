package org.openfitnessframework.off.catalogue.server.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * A test gateway: an ES256 and an RS256 key pair generated at test time (never committed), their
 * JWKS served over HTTP, and signed tokens. Used by the server tests and the E2E tests.
 */
public final class TestGateway implements AutoCloseable {

  /** The ES256 key id. */
  public static final String EC_KID = "test-es256";

  /** The RS256 key id. */
  public static final String RSA_KID = "test-rs256";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final KeyPair ec;
  private final KeyPair rsa;
  private final AtomicReference<String> jwks = new AtomicReference<>();
  private final AtomicInteger requests = new AtomicInteger();
  private @Nullable HttpServer server;

  /** Generates the keys. */
  public TestGateway() throws GeneralSecurityException {
    KeyPairGenerator ecGenerator = KeyPairGenerator.getInstance("EC");
    ecGenerator.initialize(new ECGenParameterSpec("secp256r1"));
    ec = ecGenerator.generateKeyPair();
    KeyPairGenerator rsaGenerator = KeyPairGenerator.getInstance("RSA");
    rsaGenerator.initialize(2048);
    rsa = rsaGenerator.generateKeyPair();
    jwks.set(jwks(EC_KID, RSA_KID));
  }

  /** The JWKS with the two public keys under the given key ids. */
  public String jwks(String ecKid, String rsaKid) {
    ECPublicKey e = (ECPublicKey) ec.getPublic();
    RSAPublicKey r = (RSAPublicKey) rsa.getPublic();
    return "{\"keys\":[{\"kty\":\"EC\",\"crv\":\"P-256\",\"use\":\"sig\",\"kid\":\""
        + ecKid
        + "\",\"x\":\""
        + b64(unsigned(e.getW().getAffineX(), 32))
        + "\",\"y\":\""
        + b64(unsigned(e.getW().getAffineY(), 32))
        + "\"},{\"kty\":\"RSA\",\"alg\":\"RS256\",\"kid\":\""
        + rsaKid
        + "\",\"n\":\""
        + b64(stripSign(r.getModulus().toByteArray()))
        + "\",\"e\":\""
        + b64(r.getPublicExponent().toByteArray())
        + "\"}]}";
  }

  /** Replaces the served JWKS (e.g. a key rotation or a broken document). */
  public void serve(String document) {
    jwks.set(document);
  }

  /** How often the JWKS was fetched. */
  public int jwksRequests() {
    return requests.get();
  }

  /**
   * Serves the JWKS at {@code /jwks.json}.
   *
   * @param host interface to bind, e.g. {@code 127.0.0.1} or {@code 0.0.0.0}
   * @param port port, {@code 0} for a free one
   * @return the bound port
   */
  public int start(String host, int port) throws IOException {
    HttpServer created = HttpServer.create(new InetSocketAddress(host, port), 0);
    created.createContext(
        "/jwks.json",
        exchange -> {
          requests.incrementAndGet();
          byte[] body = jwks.get().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/jwk-set+json");
          exchange.sendResponseHeaders(200, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    created.start();
    server = created;
    return created.getAddress().getPort();
  }

  @Override
  public void close() {
    HttpServer running = server;
    if (running != null) {
      running.stop(0);
    }
  }

  /** Claims of a valid publisher token for the issuer and audience, valid for 5 minutes. */
  public static Map<String, Object> claims(String issuer, String audience, String sub) {
    long now = Instant.now().getEpochSecond();
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", issuer);
    claims.put("aud", audience);
    claims.put("sub", sub);
    claims.put("iat", now);
    claims.put("exp", now + 300);
    return claims;
  }

  /** An ES256 token with the default key id. */
  public String es256(Map<String, Object> claims) {
    return token(header("ES256", EC_KID), claims);
  }

  /** An RS256 token with the default key id. */
  public String rs256(Map<String, Object> claims) {
    return token(header("RS256", RSA_KID), claims);
  }

  /** A header with {@code alg}, {@code kid} and {@code typ}. */
  public static Map<String, Object> header(String alg, @Nullable String kid) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", alg);
    if (kid != null) {
      header.put("kid", kid);
    }
    header.put("typ", "JWT");
    return header;
  }

  /**
   * Signs a token with the key that fits the header's {@code alg}: ES256 with the EC key, RS256
   * with the RSA key, anything else with an empty signature.
   */
  public String token(Map<String, Object> header, Map<String, Object> claims) {
    String input = b64(JSON.writeValueAsBytes(header)) + "." + b64(JSON.writeValueAsBytes(claims));
    return input + "." + b64(sign(String.valueOf(header.get("alg")), input));
  }

  /** Signs raw header and payload JSON (for malformed documents). */
  public String rawToken(String alg, String headerJson, String payloadJson) {
    String input =
        b64(headerJson.getBytes(StandardCharsets.UTF_8))
            + "."
            + b64(payloadJson.getBytes(StandardCharsets.UTF_8));
    return input + "." + b64(sign(alg, input));
  }

  private byte[] sign(String alg, String input) {
    try {
      PrivateKey key;
      Signature signature;
      switch (alg) {
        case "ES256" -> {
          key = ec.getPrivate();
          signature = Signature.getInstance("SHA256withECDSAinP1363Format");
        }
        case "RS256" -> {
          key = rsa.getPrivate();
          signature = Signature.getInstance("SHA256withRSA");
        }
        default -> {
          return new byte[0];
        }
      }
      signature.initSign(key);
      signature.update(input.getBytes(StandardCharsets.US_ASCII));
      return signature.sign();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String b64(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static byte[] stripSign(byte[] bytes) {
    return bytes.length > 1 && bytes[0] == 0 ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
  }

  private static byte[] unsigned(BigInteger value, int length) {
    byte[] bytes = stripSign(value.toByteArray());
    byte[] padded = new byte[length];
    System.arraycopy(bytes, 0, padded, length - bytes.length, bytes.length);
    return padded;
  }
}
