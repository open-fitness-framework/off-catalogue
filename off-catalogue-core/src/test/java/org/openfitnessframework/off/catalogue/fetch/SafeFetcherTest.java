package org.openfitnessframework.off.catalogue.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SafeFetcherTest {

  private static final String OK = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}";

  private ScriptedServer server;
  private final AtomicInteger resolutions = new AtomicInteger();

  @BeforeEach
  void start() throws IOException {
    server = new ScriptedServer();
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
  }

  /** Resolves the test names to loopback, private or public addresses; everything else fails. */
  private InetAddress[] resolve(String host) throws IOException {
    resolutions.incrementAndGet();
    return switch (host) {
      case "gateway.test", "evil.test", "localhost", "127.0.0.1" ->
          new InetAddress[] {ip(127, 0, 0, 1)};
      case "private.test" -> new InetAddress[] {ip(10, 1, 2, 3)};
      case "mixed.test" -> new InetAddress[] {ip(93, 184, 215, 14), ip(192, 168, 1, 1)};
      default -> throw new UnknownHostException("unknown");
    };
  }

  private static InetAddress ip(int a, int b, int c, int d) throws UnknownHostException {
    return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
  }

  private SafeFetcher fetcher(Set<String> allowed, int maxBytes, Duration timeout) {
    return new SafeFetcher(
        new FetchPolicy(allowed, maxBytes, timeout),
        this::resolve,
        (SSLSocketFactory) SSLSocketFactory.getDefault());
  }

  private SafeFetcher fetcher(String... allowed) {
    return fetcher(Set.of(allowed), 1024, Duration.ofSeconds(2));
  }

  private String url(String host, String path) {
    return "http://" + host + ":" + server.port() + path;
  }

  private static String body(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  @Test
  void fetchesFromAnAllowlistedHostOverPlainHttp() throws Exception {
    server.then(OK);

    byte[] body =
        fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/jwks?a=1#frag")), true);

    assertThat(body(body)).isEqualTo("{}");
    assertThat(server.requests.get(0))
        .startsWith("GET /jwks?a=1 HTTP/1.1\r\n")
        .contains("Host: gateway.test:" + server.port() + "\r\n")
        .contains("Connection: close\r\n")
        .contains("Accept-Encoding: identity\r\n");
    // Resolved once, then connected to the checked address
    assertThat(resolutions).hasValue(1);
  }

  @Test
  void refusesPlainHttpUnlessAllowedForThisHost() {
    assertThatThrownBy(() -> fetcher().fetch(URI.create(url("gateway.test", "/")), true))
        .hasMessage("plain http for a host that is not on the allowlist");
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), false))
        .hasMessage("plain http for a host that is not on the allowlist");
    assertThat(server.requests).isEmpty();
  }

  @Test
  void refusesBlockedAddressesOfHostsNotOnTheAllowlist() {
    assertThatThrownBy(() -> fetcher().fetch(URI.create("https://private.test/jwks"), false))
        .hasMessage("address refused");
    // Every resolved address is checked, not only the first
    assertThatThrownBy(() -> fetcher().fetch(URI.create("https://mixed.test/jwks"), false))
        .hasMessage("address refused");
    assertThatThrownBy(
            () -> fetcher().fetch(URI.create("https://localhost:" + server.port()), false))
        .hasMessage("address refused");
    assertThat(server.requests).isEmpty();
  }

  @Test
  void refusesUnusableUrls() {
    SafeFetcher fetcher = fetcher("gateway.test");
    assertThatThrownBy(() -> fetcher.fetch(URI.create("/relative"), true))
        .hasMessage("not an absolute URL");
    assertThatThrownBy(() -> fetcher.fetch(URI.create("ftp://gateway.test/x"), true))
        .hasMessage("scheme other than https and http");
    assertThatThrownBy(() -> fetcher.fetch(URI.create("https://user@gateway.test/x"), true))
        .hasMessage("URL with user information");
    assertThatThrownBy(() -> fetcher.fetch(URI.create("https:///x"), true))
        .hasMessage("URL without host");
    assertThatThrownBy(() -> fetcher.fetch(URI.create("https://unknown.test/x"), true))
        .hasMessage("host not found");
  }

  @Test
  void followsUpToThreeCheckedRedirects() throws Exception {
    String redirect = "HTTP/1.1 302 Found\r\nLocation: /next\r\nContent-Length: 0\r\n\r\n";
    server.then(redirect).then(redirect).then(redirect).then(OK);

    assertThat(body(fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), true)))
        .isEqualTo("{}");
    assertThat(server.requests).hasSize(4);

    server.then(redirect).then(redirect).then(redirect).then(redirect).then(OK);
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), true))
        .hasMessage("too many redirects");
  }

  @Test
  void aRedirectToABlockedAddressIsRefused() {
    // EC-6: the allowlisted gateway redirects to a host that resolves to a private address
    server.then("HTTP/1.1 307 Temporary Redirect\r\nLocation: https://private.test/x\r\n\r\n");
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), true))
        .hasMessage("address refused");

    server.then("HTTP/1.1 301 Moved\r\nLocation: " + url("evil.test", "/") + "\r\n\r\n");
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), true))
        .hasMessage("plain http for a host that is not on the allowlist");

    server.then("HTTP/1.1 308 Permanent\r\n\r\n");
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create(url("gateway.test", "/")), true))
        .hasMessage("redirect without location");
  }

  @Test
  void enforcesTheSizeLimit() {
    SafeFetcher small = fetcher(Set.of("gateway.test"), 4, Duration.ofSeconds(2));
    URI uri = URI.create(url("gateway.test", "/"));

    server.then("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n12345");
    assertThatThrownBy(() -> small.fetch(uri, true)).hasMessage("response too large");
    server.then("HTTP/1.1 200 OK\r\n\r\n12345");
    assertThatThrownBy(() -> small.fetch(uri, true)).hasMessage("response too large");
    server.then(
        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\n123\r\n2\r\n45\r\n0\r\n\r\n");
    assertThatThrownBy(() -> small.fetch(uri, true)).hasMessage("response too large");
  }

  @Test
  void readsChunkedAndUnframedBodies() throws Exception {
    URI uri = URI.create(url("gateway.test", "/"));
    server.then(
        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2;ext=1\r\n{\"\r\n1\r\n}\r\n0\r\nX-Trailer: y\r\n\r\n");
    assertThat(body(fetcher("gateway.test").fetch(uri, true))).isEqualTo("{\"}");
    server.then("HTTP/1.0 200 OK\n\n{\"a\":1}");
    assertThat(body(fetcher("gateway.test").fetch(uri, true))).isEqualTo("{\"a\":1}");
  }

  @Test
  void tellsTemporaryFromPermanentFailures() throws Exception {
    URI uri = URI.create(url("gateway.test", "/"));
    Map<Integer, Boolean> statuses =
        Map.of(404, false, 410, false, 403, false, 500, true, 503, true, 429, true, 408, true);
    for (Map.Entry<Integer, Boolean> c : statuses.entrySet()) {
      server.then("HTTP/1.1 " + c.getKey() + " X\r\nContent-Length: 0\r\n\r\n");
      assertThatThrownBy(() -> fetcher("gateway.test").fetch(uri, true))
          .isInstanceOfSatisfying(
              FetchException.class,
              e -> assertThat(e.isTemporary()).as("status " + c.getKey()).isEqualTo(c.getValue()))
          .hasMessage("status " + c.getKey());
    }
    server.then("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}");
    SafeFetcher.Document document = fetcher("gateway.test").fetchDocument(uri, true);
    assertThat(document.contentType()).isEqualTo("application/json");
    assertThat(body(document.body())).isEqualTo("{}");
    server.then("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n{}");
    assertThatThrownBy(() -> fetcher("gateway.test").fetch(uri, true))
        .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isTrue());
    assertThatThrownBy(() -> fetcher().fetch(URI.create("https://private.test/jwks"), false))
        .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isFalse());
  }

  @Test
  void refusesBrokenOrUnexpectedResponses() {
    URI uri = URI.create(url("gateway.test", "/"));
    Map<String, String> cases =
        Map.of(
            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n", "status 404",
            "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 2\r\n\r\n{}",
                "encoded response",
            "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n{}", "truncated response",
            "HTTP/1.1 200 OK\r\nContent-Length: x\r\n\r\n{}", "invalid HTTP response",
            "HTTP/1.1 200 OK\r\nContent-Length: -1\r\n\r\n{}", "invalid HTTP response",
            "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n{}",
                "invalid HTTP response",
            "SSH-2.0\r\n\r\n", "invalid HTTP response",
            "HTTP/1.1 200 OK\r\nno colon\r\n\r\n", "invalid HTTP response",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip\r\n\r\n", "unsupported transfer encoding",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n",
                "invalid chunked response");
    for (Map.Entry<String, String> c : cases.entrySet()) {
      server.then(c.getKey());
      assertThatThrownBy(() -> fetcher("gateway.test").fetch(uri, true))
          .as(c.getKey())
          .hasMessage(c.getValue());
    }
    server.then("HTTP/1.1 200 OK\r\nX-Long: " + "a".repeat(17_000) + "\r\n\r\n");
    assertThatThrownBy(() -> fetcher("gateway.test").fetch(uri, true))
        .hasMessage("response headers too large");
    server.then("HTTP/1.1 200 OK\r\n");
    assertThatThrownBy(() -> fetcher("gateway.test").fetch(uri, true))
        .hasMessage("truncated response");
  }

  @Test
  void enforcesTheTimeLimitAlsoForSlowDrips() {
    SafeFetcher quick = fetcher(Set.of("gateway.test"), 1024, Duration.ofMillis(400));
    URI uri = URI.create(url("gateway.test", "/"));

    server.then(out -> Thread.sleep(2000));
    long start = System.nanoTime();
    assertThatThrownBy(() -> quick.fetch(uri, true)).hasMessage("time limit exceeded");
    assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(1500);

    server.then(out -> {
      out.write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      for (int i = 0; i < 20; i++) {
        out.write('x');
        out.flush();
        Thread.sleep(100);
      }
    });
    start = System.nanoTime();
    assertThatThrownBy(() -> quick.fetch(uri, true)).hasMessage("time limit exceeded");
    assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(1500);
  }

  @Test
  void aSlowResolverCountsAgainstTheTimeLimit() {
    SafeFetcher fetcher =
        new SafeFetcher(
            new FetchPolicy(Set.of(), 1024, Duration.ofMillis(200)),
            host -> {
              try {
                Thread.sleep(2000);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return new InetAddress[0];
            },
            (SSLSocketFactory) SSLSocketFactory.getDefault());
    assertThatThrownBy(() -> fetcher.fetch(URI.create("https://slow.test/"), false))
        .hasMessage("time limit exceeded");
  }

  @Test
  void aClosedPortIsAFailedFetch() {
    // Port 1 is privileged: nothing in the test run can listen there. A freed ephemeral port
    // may be handed to another socket and answer.
    assertThatThrownBy(
            () -> fetcher("gateway.test").fetch(URI.create("http://gateway.test:1"), true))
        .hasMessage("connection failed");
  }

  // --- HTTPS with a certificate generated at test time ---

  @TempDir Path keys;

  private KeyStore generatedKeyStore() throws Exception {
    Path store = keys.resolve("tls.p12");
    Process keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "tls",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=localhost",
                "-ext",
                "san=dns:localhost",
                "-validity",
                "1",
                "-storetype",
                "PKCS12",
                "-keystore",
                store.toString(),
                "-storepass",
                "test-only",
                "-keypass",
                "test-only")
            .redirectErrorStream(true)
            .start();
    try (InputStream out = keytool.getInputStream()) {
      out.readAllBytes();
    }
    assertThat(keytool.waitFor()).isZero();
    KeyStore keyStore = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keyStore.load(in, "test-only".toCharArray());
    }
    return keyStore;
  }

  @Test
  void fetchesOverHttpsWithHostNameVerification() throws Exception {
    KeyStore keyStore = generatedKeyStore();
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keyStore, "test-only".toCharArray());
    SSLContext serverContext = SSLContext.getInstance("TLS");
    serverContext.init(kmf.getKeyManagers(), null, null);
    TrustManagerFactory tmf =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(keyStore);
    SSLContext clientContext = SSLContext.getInstance("TLS");
    clientContext.init(null, tmf.getTrustManagers(), null);

    HttpsServer https =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    https.setHttpsConfigurator(new HttpsConfigurator(serverContext));
    https.createContext(
        "/jwks",
        exchange -> {
          byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    https.start();
    try {
      int port = https.getAddress().getPort();
      FetchPolicy policy =
          new FetchPolicy(Set.of("localhost", "127.0.0.1"), 1024, Duration.ofSeconds(5));
      SafeFetcher trusting =
          new SafeFetcher(policy, this::resolve, clientContext.getSocketFactory());

      assertThat(body(trusting.fetch(URI.create("https://localhost:" + port + "/jwks"), false)))
          .isEqualTo("{\"keys\":[]}");
      // The certificate names localhost, not the IP address
      assertThatThrownBy(
              () -> trusting.fetch(URI.create("https://127.0.0.1:" + port + "/jwks"), false))
          .hasMessage("TLS failed");
      // Not trusted by the default trust store
      SafeFetcher defaults =
          new SafeFetcher(policy, this::resolve, (SSLSocketFactory) SSLSocketFactory.getDefault());
      assertThatThrownBy(
              () -> defaults.fetch(URI.create("https://localhost:" + port + "/jwks"), false))
          .hasMessage("TLS failed");
    } finally {
      https.stop(0);
    }
  }

  @Test
  void theDefaultConstructorUsesTheSystemResolver() {
    SafeFetcher fetcher = new SafeFetcher(new FetchPolicy(Set.of(), 1024, Duration.ofSeconds(1)));
    assertThat(fetcher.policy().maxBytes()).isEqualTo(1024);
    assertThatThrownBy(() -> fetcher.fetch(URI.create("https://localhost/"), false))
        .hasMessage("address refused");
  }
}
