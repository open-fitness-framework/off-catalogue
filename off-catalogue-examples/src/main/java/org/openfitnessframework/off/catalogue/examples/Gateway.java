package org.openfitnessframework.off.catalogue.examples;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The example environment's test gateway: an ES256 key pair generated when it starts (never written
 * anywhere), its JWKS at {@code GET /jwks.json}, and short-lived publisher tokens for the loader at
 * {@code POST /token}. It is reachable on the environment's internal network only; it is a test
 * gateway and must never guard real data.
 */
public final class Gateway implements AutoCloseable {

  /**
   * Prefix of the key id. Each start gets a new key id, so that an OFC that cached the key of an
   * earlier start fetches the new one at once (it refetches for an unknown {@code kid}).
   */
  public static final String KID_PREFIX = "examples-gateway-es256-";

  /** Lifetime of a token in seconds. */
  public static final long LIFETIME_SECONDS = 300;

  /** The settings of the tokens. */
  public record Settings(
      String issuer, String audience, String subject, String label, String role) {}

  private final Settings settings;
  private final Clock clock;
  private final KeyPair key;
  private final String kid;
  private final HttpServer server;

  private Gateway(Settings settings, Clock clock, InetSocketAddress address)
      throws IOException, GeneralSecurityException {
    this.settings = settings;
    this.clock = clock;
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    this.key = generator.generateKeyPair();
    this.kid = KID_PREFIX + java.util.UUID.randomUUID();
    this.server = HttpServer.create(address, 0);
    server.createContext("/jwks.json", this::jwks);
    server.createContext("/token", this::token);
  }

  /** Generates the key and starts serving. */
  public static Gateway start(Settings settings, Clock clock, InetSocketAddress address)
      throws IOException, GeneralSecurityException {
    Gateway gateway = new Gateway(settings, clock, address);
    gateway.server.start();
    return gateway;
  }

  /** The bound port. */
  public int port() {
    return server.getAddress().getPort();
  }

  /** The key id of this start's key. */
  public String kid() {
    return kid;
  }

  /** The public key. */
  public ECPublicKey publicKey() {
    return (ECPublicKey) key.getPublic();
  }

  /** The JWKS document. */
  public String jwksDocument() {
    ECPublicKey pub = publicKey();
    Map<String, Object> jwk = new LinkedHashMap<>();
    jwk.put("kty", "EC");
    jwk.put("crv", "P-256");
    jwk.put("use", "sig");
    jwk.put("alg", "ES256");
    jwk.put("kid", kid);
    jwk.put("x", Es256.b64(Es256.bytes(pub.getW().getAffineX())));
    jwk.put("y", Es256.b64(Es256.bytes(pub.getW().getAffineY())));
    return Json.write(Map.of("keys", List.of(jwk)));
  }

  /** A publisher token, valid for {@link #LIFETIME_SECONDS}. */
  public String issue() {
    long now = clock.instant().getEpochSecond();
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "ES256");
    header.put("kid", kid);
    header.put("typ", "JWT");
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", settings.issuer());
    claims.put("aud", settings.audience());
    claims.put("sub", settings.subject());
    claims.put("iat", now);
    claims.put("exp", now + LIFETIME_SECONDS);
    claims.put("roles", List.of(settings.role()));
    claims.put("org_name", settings.label());
    String input =
        Es256.b64(Json.write(header).getBytes(StandardCharsets.UTF_8))
            + "."
            + Es256.b64(Json.write(claims).getBytes(StandardCharsets.UTF_8));
    byte[] signature = Es256.sign(key.getPrivate(), input.getBytes(StandardCharsets.US_ASCII));
    return input + "." + Es256.b64(signature);
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void jwks(HttpExchange exchange) throws IOException {
    respond(exchange, "GET", "application/jwk-set+json", jwksDocument());
  }

  private void token(HttpExchange exchange) throws IOException {
    respond(exchange, "POST", "text/plain; charset=utf-8", issue());
  }

  private static void respond(HttpExchange exchange, String method, String type, String body)
      throws IOException {
    try (exchange) {
      exchange.getRequestBody().readAllBytes();
      if (!exchange.getRequestMethod().equals(method)) {
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", type);
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.sendResponseHeaders(200, bytes.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
      }
    }
  }

  /** The settings from the environment, with the example environment's defaults. */
  static Settings settings(Map<String, String> env) {
    return new Settings(
        env.getOrDefault("GATEWAY_ISSUER", "https://gateway.examples.test/"),
        env.getOrDefault("GATEWAY_AUDIENCE", "off-catalogue-examples"),
        env.getOrDefault("GATEWAY_SUBJECT", "off-examples-loader"),
        env.getOrDefault("GATEWAY_LABEL", "OFF specification examples (test only)"),
        env.getOrDefault("GATEWAY_ROLE", "ofc:publish"));
  }

  /**
   * Runs the test gateway of the example environment on {@code GATEWAY_PORT} (default 8099), with
   * {@code GATEWAY_ISSUER}, {@code GATEWAY_AUDIENCE}, {@code GATEWAY_SUBJECT}, {@code
   * GATEWAY_LABEL} and {@code GATEWAY_ROLE}.
   */
  public static void main(String[] args) throws Exception {
    Map<String, String> env = System.getenv();
    int port = Integer.parseInt(env.getOrDefault("GATEWAY_PORT", "8099"));
    Gateway gateway = start(settings(env), Clock.systemUTC(), new InetSocketAddress(port));
    System.out.println(
        "gateway: test gateway with a key generated at start, JWKS and tokens on port "
            + gateway.port());
  }
}
