package org.openfitnessframework.off.catalogue.e2e;

import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.TestTls;

/**
 * The report issuers of the E2E tests (PROJ-7): an HTTPS server on the runner that serves issuer
 * JWKS with the TLS key of the throwaway test CA ({@code deploy/test-tls.sh}, generated when the
 * test environment starts). The OFC container reaches it as {@code host.docker.internal}, which is
 * on its fetch allowlist and trusts the CA through {@code OFC_FETCH_CA_FILE}.
 */
final class TestIssuer {

  /** The password of the throwaway key store written by {@code deploy/test-tls.sh}. */
  private static final String PASSWORD = "test-only-tls";

  private static final Object LOCK = new Object();
  private static @Nullable TestIssuer instance;

  private record Answer(int status, String contentType, String body) {
    byte[] bytes() {
      return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  private final Map<String, Answer> answers = new ConcurrentHashMap<>();
  private final String host;
  private final int port;

  private TestIssuer(HttpsServer server, String host) {
    this.host = host;
    this.port = server.getAddress().getPort();
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            Answer answer = answers.get(exchange.getRequestURI().getPath());
            if (answer == null) {
              exchange.sendResponseHeaders(404, -1);
              return;
            }
            exchange.getResponseHeaders().add("Content-Type", answer.contentType());
            byte[] body = answer.bytes();
            exchange.sendResponseHeaders(answer.status(), body.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(body);
            }
          }
        });
  }

  /** The issuer server, started once per test run. */
  static TestIssuer get() {
    synchronized (LOCK) {
      TestIssuer existing = instance;
      if (existing == null) {
        Path dir = Path.of(TestEnvironment.env("OFC_E2E_TLS_DIR", "/tmp/ofc-test-tls"));
        try {
          HttpsServer server =
              TestTls.start(
                  dir.resolve("issuer.p12"),
                  PASSWORD,
                  TestEnvironment.env("OFC_E2E_ISSUER_BIND", "0.0.0.0"),
                  Integer.parseInt(TestEnvironment.env("OFC_E2E_ISSUER_PORT", "8443")));
          existing =
              new TestIssuer(
                  server, TestEnvironment.env("OFC_E2E_ISSUER_HOST", "host.docker.internal"));
        } catch (IOException e) {
          throw new IllegalStateException("Cannot start the test issuer server", e);
        }
        instance = existing;
      }
      return existing;
    }
  }

  /**
   * The issuer URI of a path, as the OFC fetches it.
   *
   * @param path e.g. {@code /issuers/<run>/a/jwks}
   * @return {@code https://host.docker.internal:8443/issuers/<run>/a/jwks}
   */
  String uri(String path) {
    return "https://" + host + ":" + port + path;
  }

  /** An issuer URI on a port where nothing listens: the connection fails. */
  String unreachable(String path) {
    return "https://" + host + ":1" + path;
  }

  /** Serves a JWKS at a path. */
  void serveJwks(String path, byte[] jwks) {
    answers.put(
        path,
        new Answer(
            200,
            "application/jwk-set+json",
            new String(jwks, java.nio.charset.StandardCharsets.UTF_8)));
  }
}
