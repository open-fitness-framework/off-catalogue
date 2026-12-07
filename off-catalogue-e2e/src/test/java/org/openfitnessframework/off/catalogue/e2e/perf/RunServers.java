package org.openfitnessframework.off.catalogue.e2e.perf;

import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.openfitnessframework.off.catalogue.fetch.TestTls;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;

/**
 * The servers the run provides on the runner, as the E2E tests do (PROJ-5, PROJ-7): the test
 * gateway's JWKS on port 8099 and the test issuer's JWKS over HTTPS on port 8443, with the TLS key
 * the test environment generated. The OFC container reaches both as {@code host.docker.internal}.
 * All keys are generated or derived at run time.
 */
final class RunServers implements AutoCloseable {

  /** The password of the throwaway key store written by {@code deploy/test-tls.sh}. */
  private static final String TLS_PASSWORD = "test-only-tls";

  private static final String ISSUER_PATH = "/perf/issuer/jwks";

  private final TestGateway gateway;
  private final HttpsServer issuer;
  private final String issuerHost;
  private final AtomicReference<byte[]> jwks = new AtomicReference<>(new byte[0]);
  private final AtomicReference<CachedToken> token =
      new AtomicReference<>(new CachedToken("", Instant.EPOCH));

  private record CachedToken(String value, Instant renewAt) {}

  RunServers(Path tlsDir) throws IOException, GeneralSecurityException {
    String host = env("OFC_E2E_ISSUER_HOST", "host.docker.internal");
    this.issuerHost = host;
    this.gateway = new TestGateway();
    gateway.start("0.0.0.0", Integer.parseInt(env("OFC_E2E_GATEWAY_PORT", "8099")));
    this.issuer =
        TestTls.start(
            tlsDir.resolve("issuer.p12"),
            env("PERF_TLS_PASSWORD", TLS_PASSWORD),
            "0.0.0.0",
            Integer.parseInt(env("OFC_E2E_ISSUER_PORT", "8443")));
    issuer.createContext(
        ISSUER_PATH,
        exchange -> {
          try (exchange) {
            byte[] body = jwks.get();
            exchange.getResponseHeaders().add("Content-Type", "application/jwk-set+json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(body);
            }
          }
        });
  }

  private static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  /** The URI of the test issuer, as the OFC fetches it. */
  String issuerUri() {
    return "https://" + issuerHost + ":" + issuer.getAddress().getPort() + ISSUER_PATH;
  }

  void serveIssuerJwks(byte[] document) {
    jwks.set(document.clone());
  }

  /** A publisher token of the run's publisher (renewed every minute; valid for five). */
  String publishToken() {
    CachedToken cached = token.get();
    if (Instant.now().isBefore(cached.renewAt())) {
      return cached.value();
    }
    Map<String, Object> claims =
        TestGateway.claims("https://gateway.test/", "off-catalogue-test", DataSet.PUBLISHER_SUB);
    claims.put("roles", List.of("ofc:publish"));
    claims.put("org_name", DataSet.PUBLISHER_LABEL);
    String value = gateway.es256(claims);
    token.set(new CachedToken(value, Instant.now().plusSeconds(60)));
    return value;
  }

  @Override
  public void close() {
    gateway.close();
    issuer.stop(0);
  }
}
