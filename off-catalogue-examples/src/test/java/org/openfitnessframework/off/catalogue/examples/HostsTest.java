package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PROJ-11 AC-4: the issuer host serves each issuer's JWKS; the test gateway issues tokens. */
class HostsTest {

  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final Examples EXAMPLES = Examples.read(Repository.examples());

  /** A GET; the JDK sends the URL's host as {@code Host}, which the issuer host routes by. */
  private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create(url)).GET().build(),
        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  @Test
  void servesEachIssuersPublicKeysAtItsIssuerPath() throws Exception {
    try (IssuerHost host =
        IssuerHost.http(
            IssuerHost.documents(EXAMPLES),
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      // The documents by host and path; the routing itself is shown over HTTPS below
      Map<String, byte[]> documents = IssuerHost.documents(EXAMPLES);
      assertThat(documents).hasSameSizeAs(EXAMPLES.issuers());
      EXAMPLES
          .issuers()
          .forEach((issuer, keys) -> {
            URI uri = URI.create(issuer);
            byte[] document = documents.get(uri.getHost() + uri.getRawPath());
            assertThat(document).as(issuer).isNotNull();
            Map<String, Object> jwks =
                Json.object(Json.parse(document == null ? new byte[0] : document), issuer);
            List<Object> served = Json.array(jwks, "keys");
            assertThat(served).hasSameSizeAs(keys);
            for (Object key : served) {
              Map<String, Object> jwk = Json.object(key, "key");
              assertThat(jwk).doesNotContainKey("d").containsEntry("crv", "P-256");
              assertThat(Json.string(jwk, "kid")).startsWith(issuer + "#");
            }
          });
      HttpResponse<String> unknown = get(HTTP, "http://127.0.0.1:" + host.port() + "/issuer");
      assertThat(unknown.statusCode()).isEqualTo(404);
    }
  }

  @Test
  void servesOverHttpsWithAKeyStoreMadeNow(@TempDir Path temp) throws Exception {
    Path store = temp.resolve("issuer.p12");
    Process keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "issuer",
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
                "test-only-tls",
                "-keypass",
                "test-only-tls")
            .redirectErrorStream(true)
            .start();
    keytool.getInputStream().readAllBytes();
    assertThat(keytool.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(keytool.exitValue()).isZero();

    Map<String, byte[]> documents =
        Map.of("localhost/off/issuer", "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8));
    try (IssuerHost host =
        IssuerHost.https(
            documents,
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
            store,
            "test-only-tls".toCharArray())) {
      KeyStore keys = KeyStore.getInstance("PKCS12");
      try (var in = Files.newInputStream(store)) {
        keys.load(in, "test-only-tls".toCharArray());
      }
      Certificate certificate = keys.getCertificate("issuer");
      KeyStore trust = KeyStore.getInstance("PKCS12");
      trust.load(null, null);
      trust.setCertificateEntry("issuer", certificate);
      TrustManagerFactory factory =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      factory.init(trust);
      SSLContext tls = SSLContext.getInstance("TLS");
      tls.init(null, factory.getTrustManagers(), null);
      HttpClient client =
          HttpClient.newBuilder().sslContext(tls).sslParameters(new SSLParameters()).build();
      HttpResponse<String> response =
          get(client, "https://localhost:" + host.port() + "/off/issuer");
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).isEqualTo("{\"keys\":[]}");
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValue("application/jwk-set+json");
    }
  }

  @Test
  void theGatewayServesItsJwksAndSignsTokensWithTheGeneratedKey() throws Exception {
    Clock fixed = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC);
    try (Gateway gateway =
        Gateway.start(
            Gateway.settings(Map.of("GATEWAY_ISSUER", "https://gw.test/")),
            fixed,
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      String base = "http://127.0.0.1:" + gateway.port();
      HttpResponse<String> jwks = get(HTTP, base + "/jwks.json");
      assertThat(jwks.statusCode()).isEqualTo(200);
      Map<String, Object> key =
          Json.object(Json.array(Json.object(Json.parse(jwks.body()), "jwks"), "keys").get(0), "k");
      assertThat(key).doesNotContainKey("d").containsEntry("kid", gateway.kid());
      assertThat(gateway.kid()).startsWith(Gateway.KID_PREFIX);
      ECPublicKey published =
          Es256.publicKey(
              Es256.unsigned(Json.string(key, "x")), Es256.unsigned(Json.string(key, "y")));
      assertThat(published).isEqualTo(gateway.publicKey());

      HttpResponse<String> token =
          HTTP.send(
              HttpRequest.newBuilder(URI.create(base + "/token"))
                  .POST(HttpRequest.BodyPublishers.noBody())
                  .build(),
              HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      assertThat(token.statusCode()).isEqualTo(200);
      String[] parts = token.body().split("\\.");
      assertThat(parts).hasSize(3);
      byte[] input = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
      assertThat(Es256.verify(published, input, Base64.getUrlDecoder().decode(parts[2]))).isTrue();
      Map<String, Object> claims =
          Json.object(Json.parse(Base64.getUrlDecoder().decode(parts[1])), "claims");
      assertThat(claims)
          .containsEntry("iss", "https://gw.test/")
          .containsEntry("aud", "off-catalogue-examples")
          .containsEntry("sub", "off-examples-loader")
          .containsEntry("roles", List.of("ofc:publish"))
          .containsEntry("org_name", "OFF specification examples (test only)");
      long iat = fixed.instant().getEpochSecond();
      assertThat(Json.write(claims))
          .contains("\"iat\":" + iat)
          .contains("\"exp\":" + (iat + Gateway.LIFETIME_SECONDS));

      HttpResponse<String> wrongMethod = get(HTTP, base + "/token");
      assertThat(wrongMethod.statusCode()).isEqualTo(405);
    }
  }
}
