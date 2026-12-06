package org.openfitnessframework.off.catalogue.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsServer;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PROJ-7 AC-17: OFC_FETCH_CA_FILE. */
class TrustedCertificatesTest {

  @TempDir Path dir;

  private static InetAddress[] loopback(String host) {
    return new InetAddress[] {InetAddress.getLoopbackAddress()};
  }

  @Test
  void trustsTheCertificatesOfTheFileForIssuerFetches() throws Exception {
    TestTls tls = TestTls.generate(dir, "localhost");
    HttpsServer server = tls.start();
    server.createContext(
        "/jwks",
        exchange -> {
          byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/jwk-set+json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    try {
      String url = "https://localhost:" + server.getAddress().getPort() + "/jwks";
      FetchPolicy policy = new FetchPolicy(Set.of("localhost"), 1024, Duration.ofSeconds(5));
      IssuerJwksFetcher trusting =
          new IssuerJwksFetcher(
              new SafeFetcher(
                  policy,
                  TrustedCertificatesTest::loopback,
                  TrustedCertificates.socketFactory(tls.certificatePem())));
      assertThat(new String(trusting.fetch(url), StandardCharsets.UTF_8))
          .isEqualTo("{\"keys\":[]}");

      // Without the file: the JDK's trust store does not know the certificate
      IssuerJwksFetcher plain =
          new IssuerJwksFetcher(
              new SafeFetcher(
                  policy,
                  TrustedCertificatesTest::loopback,
                  (SSLSocketFactory) SSLSocketFactory.getDefault()));
      assertThatThrownBy(() -> plain.fetch(url))
          .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isTrue())
          .hasMessage("TLS failed");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void refusesUnreadableFilesFilesWithoutCertificatesAndPrivateKeys() throws Exception {
    assertThatThrownBy(() -> TrustedCertificates.socketFactory(dir.resolve("missing.pem")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the file cannot be read");

    Path empty = Files.writeString(dir.resolve("empty.pem"), "nothing here\n");
    assertThatThrownBy(() -> TrustedCertificates.socketFactory(empty))
        .hasMessage("the file contains no PEM certificate");

    Path broken =
        Files.writeString(
            dir.resolve("broken.pem"),
            "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n");
    assertThatThrownBy(() -> TrustedCertificates.socketFactory(broken))
        .hasMessage("the file contains no readable certificate");

    TestTls tls = TestTls.generate(dir, "localhost");
    String certificate = Files.readString(tls.certificatePem());
    // A key block, even next to a valid certificate: built at test time, never committed
    String keyBlock = "-----BEGIN " + "PRIVATE KEY-----\nAAAA\n-----END " + "PRIVATE KEY-----\n";
    Path withKey = Files.writeString(dir.resolve("with-key.pem"), certificate + keyBlock);
    assertThatThrownBy(() -> TrustedCertificates.socketFactory(withKey))
        .hasMessage("the file contains private key material");

    assertThat(TrustedCertificates.read(tls.certificatePem())).hasSize(1);
  }

  @Test
  void issuerFetchesAreHttpsOnlyWithAJwksMediaType() throws Exception {
    FetchPolicy policy = new FetchPolicy(Set.of("localhost"), 1024, Duration.ofSeconds(5));
    IssuerJwksFetcher fetcher = new IssuerJwksFetcher(new SafeFetcher(policy));
    // Plain http is refused even for a host on the allowlist, before any connection
    assertThatThrownBy(() -> fetcher.fetch("http://localhost:1/jwks"))
        .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isFalse())
        .hasMessage("scheme other than https");
    assertThatThrownBy(() -> fetcher.fetch("not a url")).hasMessage("not a valid URL");

    assertThat(IssuerJwksFetcher.isJwksMediaType("application/jwk-set+json")).isTrue();
    assertThat(IssuerJwksFetcher.isJwksMediaType("Application/JSON; charset=utf-8")).isTrue();
    assertThat(IssuerJwksFetcher.isJwksMediaType("text/html")).isFalse();
    assertThat(IssuerJwksFetcher.isJwksMediaType(null)).isFalse();

    TestTls tls = TestTls.generate(dir, "localhost");
    HttpsServer server = tls.start();
    server.createContext(
        "/html",
        exchange -> {
          byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "text/html");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    try {
      IssuerJwksFetcher trusting =
          new IssuerJwksFetcher(
              new SafeFetcher(
                  policy,
                  TrustedCertificatesTest::loopback,
                  TrustedCertificates.socketFactory(tls.certificatePem())));
      String base = "https://localhost:" + server.getAddress().getPort();
      assertThatThrownBy(() -> trusting.fetch(base + "/html"))
          .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isFalse())
          .hasMessage("media type is not a JWKS media type");
      // 404 is permanent
      assertThatThrownBy(() -> trusting.fetch(base + "/missing"))
          .isInstanceOfSatisfying(FetchException.class, e -> assertThat(e.isTemporary()).isFalse())
          .hasMessage("status 404");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void describesIssuersWithoutQueryOrUserInformation() {
    assertThat(IssuerJwksFetcher.describe("https://user:pw@issuer.example/jwks?token=x#f"))
        .isEqualTo("https://issuer.example/jwks");
    assertThat(IssuerJwksFetcher.describe("https://issuer.example"))
        .isEqualTo("https://issuer.example/");
    assertThat(IssuerJwksFetcher.describe("urn:x:y")).isEqualTo("invalid");
    assertThat(IssuerJwksFetcher.describe("http://[bad")).isEqualTo("invalid");
    URI.create("https://issuer.example/");
  }
}
