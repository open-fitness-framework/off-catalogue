package org.openfitnessframework.off.catalogue.examples;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Serves each example issuer's JWKS (the public part of its TEST-ONLY key, with the {@code kid} of
 * its reports) at its issuer URI, e.g. {@code https://validator.example/issuer}. The issuer host
 * names reach this server as network aliases; requests are told apart by their {@code Host} header
 * and path. Over HTTPS with a certificate of the environment's throwaway test CA, or over plain
 * HTTP for tests.
 */
public final class IssuerHost implements AutoCloseable {

  private final Map<String, byte[]> documents;
  private final HttpServer server;

  private IssuerHost(Map<String, byte[]> documents, HttpServer server) {
    this.documents = documents;
    this.server = server;
    server.createContext("/", this::handle);
  }

  /** The JWKS documents of the examples' issuers: "host + path" → JSON bytes. */
  public static Map<String, byte[]> documents(Examples examples) {
    Map<String, byte[]> out = new LinkedHashMap<>();
    examples
        .issuers()
        .forEach((issuer, keys) -> {
          Map<String, Object> jwks = new LinkedHashMap<>();
          jwks.put("keys", keys);
          out.put(key(URI.create(issuer)), Json.write(jwks).getBytes(StandardCharsets.UTF_8));
        });
    return out;
  }

  /** Starts an HTTPS host with the key and certificate chain of a PKCS #12 key store. */
  public static IssuerHost https(
      Map<String, byte[]> documents, InetSocketAddress address, Path keyStore, char[] password)
      throws IOException, GeneralSecurityException {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keyStore)) {
      store.load(in, password);
    }
    KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(store, password);
    SSLContext tls = SSLContext.getInstance("TLS");
    tls.init(keys.getKeyManagers(), null, null);
    HttpsServer server = HttpsServer.create(address, 0);
    server.setHttpsConfigurator(new HttpsConfigurator(tls));
    IssuerHost host = new IssuerHost(documents, server);
    server.start();
    return host;
  }

  /** Starts a plain HTTP host (tests only; the OFC fetches issuer JWKS over HTTPS only). */
  public static IssuerHost http(Map<String, byte[]> documents, InetSocketAddress address)
      throws IOException {
    HttpServer server = HttpServer.create(address, 0);
    IssuerHost host = new IssuerHost(documents, server);
    server.start();
    return host;
  }

  /** The bound port. */
  public int port() {
    return server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String host = exchange.getRequestHeaders().getFirst("Host");
      String hostName = host == null ? "" : host.replaceFirst(":\\d+$", "");
      String path = exchange.getRequestURI().getRawPath();
      byte[] body = documents.get(hostName.toLowerCase(Locale.ROOT) + path);
      if (!exchange.getRequestMethod().equals("GET") || body == null) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      exchange.getResponseHeaders().set("Content-Type", "application/jwk-set+json");
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.sendResponseHeaders(200, body.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(body);
      }
    }
  }

  private static String key(URI issuer) {
    String path = issuer.getRawPath();
    return String.valueOf(issuer.getHost()).toLowerCase(Locale.ROOT)
        + (path == null || path.isEmpty() ? "/" : path);
  }

  /**
   * Runs the issuer host of the example environment.
   *
   * <p>Environment: {@code OFC_EXAMPLES_DIR} (the vendored examples), {@code ISSUER_HOST_PORT}
   * (default 443), {@code ISSUER_HOST_KEYSTORE} (PKCS #12 from {@code deploy/test-tls.sh}) and
   * {@code ISSUER_HOST_KEYSTORE_PASSWORD}.
   */
  public static void main(String[] args) throws Exception {
    Map<String, String> env = System.getenv();
    Examples examples = Examples.read(Path.of(env.getOrDefault("OFC_EXAMPLES_DIR", "/examples")));
    Map<String, byte[]> documents = documents(examples);
    int port = Integer.parseInt(env.getOrDefault("ISSUER_HOST_PORT", "443"));
    IssuerHost host =
        https(
            documents,
            new InetSocketAddress(port),
            Path.of(env.getOrDefault("ISSUER_HOST_KEYSTORE", "/tls/issuer.p12")),
            env.getOrDefault("ISSUER_HOST_KEYSTORE_PASSWORD", "test-only-tls").toCharArray());
    List<String> issuers = List.copyOf(examples.issuers().keySet());
    System.out.println(
        "issuer-host: serving the JWKS of "
            + issuers.size()
            + " example issuers (test keys only) on port "
            + host.port());
    issuers.forEach(issuer -> System.out.println("issuer-host:   " + issuer));
  }
}
