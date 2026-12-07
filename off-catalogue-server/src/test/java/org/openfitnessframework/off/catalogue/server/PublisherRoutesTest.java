package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.javalin.Javalin;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GET /v1/publisher end to end in the process: AC-2, AC-5, AC-7 to AC-9, AC-12, EC-1 to EC-5. */
class PublisherRoutesTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());

  /** A clock the test moves by hand, starting now. */
  static final class MutableClock extends Clock {
    private Instant now = Instant.now();

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static TestGateway gateway;
  private static int jwksPort;

  private final MutableClock cacheClock = new MutableClock();
  private @Nullable JwksCache cache;
  private Javalin app;
  private ListAppender<ILoggingEvent> logs;

  @BeforeAll
  static void startGateway() throws Exception {
    gateway = new TestGateway();
    jwksPort = gateway.start("127.0.0.1", 0);
  }

  @BeforeEach
  void setUp() {
    gateway.serve(gateway.jwks(TestGateway.EC_KID, TestGateway.RSA_KID));
    app = start(jwksPort);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(Authenticator.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(Authenticator.class)).detachAppender(logs);
    app.stop();
    JwksCache running = cache;
    if (running != null) {
      running.close();
    }
  }

  private Javalin start(int port) {
    URI jwks = URI.create("http://127.0.0.1:" + port + "/jwks.json");
    GatewaySettings settings =
        new GatewaySettings(ISS, AUD, jwks, "roles", "ofc:publish", "name", Duration.ofHours(1));
    SafeFetcher fetcher =
        new SafeFetcher(new FetchPolicy(Set.of("127.0.0.1"), 65536, Duration.ofSeconds(2)));
    JwksCache created =
        new JwksCache(
            () -> fetcher.fetch(jwks, true),
            FetchPolicy.describe(jwks),
            "gateway",
            cacheClock,
            JwksCache.Settings.withMaxAge(settings.jwksMaxAge()));
    cache = created;
    Authenticator authenticator =
        Authenticator.gateway(new TokenVerifier(settings, created::find), Clock.systemUTC());
    return serve(authenticator);
  }

  private static Javalin serve(Authenticator authenticator) {
    PublisherRoutes routes = new PublisherRoutes(authenticator);
    return CatalogueServer.create(
            "127.0.0.1", 0, TestHealth.alwaysReady(), OpenApiDocument.load(), routes::register)
        .start();
  }

  private HttpResponse<byte[]> get(Javalin server, String path, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
            .timeout(Duration.ofSeconds(10));
    if (headers.length > 0) {
      builder.headers(headers);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    List<String> errors =
        CONTRACT.validate(
            "GET",
            URI.create(path).getRawPath(),
            response.statusCode(),
            response.headers(),
            response.body());
    assertThat(errors).as("OpenAPI contract of GET %s", path).isEmpty();
    return response;
  }

  private HttpResponse<byte[]> publisher(@Nullable String token) throws Exception {
    return token == null
        ? get(app, "/v1/publisher")
        : get(app, "/v1/publisher", "Authorization", "Bearer " + token);
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(response.body());
  }

  private static Map<String, Object> claims(String sub) {
    return TestGateway.claims(ISS, AUD, sub);
  }

  private void assertUnauthorized(HttpResponse<byte[]> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    assertThat(json(response).path("code").asString()).isEqualTo("AUTHENTICATION_FAILED");
    assertThat(json(response).path("detail").asString())
        .isEqualTo("A valid gateway token is required.");
  }

  private List<String> events() {
    return logs.list.stream().map(LogEvents::text).toList();
  }

  @Test
  void answersAPublisherWithRoleAndLabel() throws Exception {
    Map<String, Object> claims = claims("publisher-1");
    claims.put("roles", List.of("ofc:publish"));
    claims.put("name", "Example Lab");

    HttpResponse<byte[]> response = publisher(gateway.es256(claims));

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    assertThat(json(response).toString())
        .isEqualTo("{\"sub\":\"publisher-1\",\"publisher\":true,\"label\":\"Example Lab\"}");
  }

  @Test
  void aValidTokenWithoutRoleOrLabelStillGets200() throws Exception {
    Map<String, Object> claims = claims("reader-1");
    claims.put("roles", "ofc:read");
    claims.put("name", "bad\u0000label");

    HttpResponse<byte[]> response = publisher(gateway.rs256(claims));

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json(response).toString()).isEqualTo("{\"sub\":\"reader-1\",\"publisher\":false}");
  }

  @Test
  void refusesInvalidTokensWithOneCode() throws Exception {
    long now = Instant.now().getEpochSecond();
    Map<String, Object> expired = claims("u");
    expired.put("exp", now - 120);
    Map<String, Object> wrongIssuer = claims("u");
    wrongIssuer.put("iss", "https://evil.test/");
    Map<String, Object> wrongAudience = claims("u");
    wrongAudience.put("aud", "other");

    Map<String, String> tokens =
        Map.of(
            "exp", gateway.es256(expired),
            "iss", gateway.es256(wrongIssuer),
            "aud", gateway.rs256(wrongAudience),
            "kid_unknown", gateway.token(TestGateway.header("ES256", "no-such-kid"), claims("u")),
            "alg", gateway.token(TestGateway.header("none", TestGateway.EC_KID), claims("u")));
    for (Map.Entry<String, String> token : tokens.entrySet()) {
      assertUnauthorized(publisher(token.getValue()));
      assertThat(events()).contains("gateway.token_rejected check=" + token.getKey());
      assertThat(String.join("\n", events())).doesNotContain(token.getValue());
    }
  }

  @Test
  void acceptsOnlyOneBearerHeader() throws Exception {
    String token = gateway.es256(claims("u"));

    assertUnauthorized(publisher(null));
    assertUnauthorized(get(app, "/v1/publisher", "Authorization", "Basic dXNlcjpwYXNz"));
    assertUnauthorized(get(app, "/v1/publisher", "Authorization", "Bearer"));
    assertUnauthorized(get(app, "/v1/publisher", "Authorization", "Bearer a b"));
    assertUnauthorized(get(app, "/v1/publisher?access_token=" + token));
    assertUnauthorized(get(app, "/v1/publisher", "Cookie", "access_token=" + token));
    assertUnauthorized(
        get(app, "/v1/publisher?access_token=" + token, "Authorization", "Bearer " + token));
    // The scheme is case-insensitive
    assertThat(get(app, "/v1/publisher", "Authorization", "bearer " + token).statusCode())
        .isEqualTo(200);
    assertThat(events())
        .contains(
            "gateway.token_rejected check=missing",
            "gateway.token_rejected check=scheme",
            "gateway.token_rejected check=malformed",
            "gateway.token_rejected check=query_token");
  }

  @Test
  void refusesTwoAuthorizationHeaders() throws Exception {
    String token = gateway.es256(claims("u"));
    String response =
        raw(
            "GET /v1/publisher HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                + token
                + "\r\nAuthorization: Bearer "
                + token
                + "\r\nConnection: close\r\n\r\n");
    assertThat(response).startsWith("HTTP/1.1 401");
    assertThat(events()).contains("gateway.token_rejected check=multiple_headers");
  }

  @Test
  void refusesOverlongHeadersWithoutParsingThem() throws Exception {
    // Within the server's header limit: refused by the OFC
    String response =
        raw(
            "GET /v1/publisher HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                + "a".repeat(8200)
                + "\r\nConnection: close\r\n\r\n");
    assertThat(response).matches("(?s)HTTP/1.1 (401|431).*");
    if (response.startsWith("HTTP/1.1 401")) {
      assertThat(events()).contains("gateway.token_rejected check=too_long");
    }
  }

  private String raw(String request) throws IOException {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), app.port())) {
      socket.setSoTimeout(5000);
      OutputStream out = socket.getOutputStream();
      out.write(request.getBytes(StandardCharsets.US_ASCII));
      out.flush();
      try (InputStream in = socket.getInputStream()) {
        return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
      }
    }
  }

  @Test
  void aKeyRotationTriggersOneRefetch() throws Exception {
    assertThat(publisher(gateway.es256(claims("u"))).statusCode()).isEqualTo(200);
    int before = gateway.jwksRequests();
    gateway.serve(gateway.jwks("rotated-ec", "rotated-rsa"));

    String rotated = gateway.token(TestGateway.header("ES256", "rotated-ec"), claims("u"));
    assertThat(publisher(rotated).statusCode()).isEqualTo(200);
    assertThat(gateway.jwksRequests()).isEqualTo(before + 1);

    // Random kids: no further refetch within 30 seconds, all 401
    for (int i = 0; i < 5; i++) {
      assertUnauthorized(
          publisher(gateway.token(TestGateway.header("ES256", "random-" + i), claims("u"))));
    }
    assertThat(gateway.jwksRequests()).isEqualTo(before + 1);
  }

  @Test
  void withoutGatewayKeysAnswers503AndReadsWork() throws Exception {
    tearDown();
    // Nothing listens on this port: every fetch fails
    int closed;
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    app = start(closed);

    HttpResponse<byte[]> response = publisher(gateway.es256(claims("u")));

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(json(response).path("code").asString()).isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
    assertThat(response.headers().firstValue("Retry-After")).isPresent();
    assertThat(get(app, "/readyz").statusCode()).isEqualTo(200);
    // A malformed token is still 401
    assertUnauthorized(publisher("not-a-jws"));
  }

  @Test
  void aStaleCopyIsUsedUntilItsMaxAge() throws Exception {
    assertThat(publisher(gateway.es256(claims("u"))).statusCode()).isEqualTo(200);
    gateway.serve("{\"keys\":[{\"kty\":\"EC\",\"d\":\"AAAA\"}]}");
    cacheClock.advance(Duration.ofMinutes(30));
    // Refused JWKS on refetch: the last good copy is used
    String unknown = gateway.token(TestGateway.header("ES256", "unknown"), claims("u"));
    assertUnauthorized(publisher(unknown));
    assertThat(publisher(gateway.es256(claims("u"))).statusCode()).isEqualTo(200);

    cacheClock.advance(Duration.ofMinutes(31));
    HttpResponse<byte[]> response = publisher(gateway.es256(claims("u")));
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(json(response).path("code").asString()).isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
  }

  @Test
  void withoutGatewayTheEndpointIsSwitchedOff() throws Exception {
    Javalin off = serve(Authenticator.notConfigured());
    try {
      HttpResponse<byte[]> response =
          get(off, "/v1/publisher", "Authorization", "Bearer " + gateway.es256(claims("u")));
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(json(response).path("code").asString()).isEqualTo("GATEWAY_NOT_CONFIGURED");
      assertThat(response.headers().firstValue("Retry-After")).isEmpty();
      assertThat(get(off, "/readyz").statusCode()).isEqualTo(200);
      assertThat(get(off, "/livez").statusCode()).isEqualTo(200);
      assertThat(Authenticator.notConfigured().configured()).isFalse();
    } finally {
      off.stop();
    }
  }
}
