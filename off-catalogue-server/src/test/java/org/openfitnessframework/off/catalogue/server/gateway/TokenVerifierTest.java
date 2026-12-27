package org.openfitnessframework.off.catalogue.server.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.jwks.JwkSet;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.slf4j.LoggerFactory;

/** AC-4, AC-6, AC-7, AC-13 and EC-3: the checks of a gateway token. */
class TokenVerifierTest {

  private static final String ISS = "https://gateway.test/";
  private static final String AUD = "off-catalogue";

  private static TestGateway gateway;
  private static JwkSet keys;

  /** One fixed time per test, so that a tick of the clock cannot move a claim over its limit. */
  private final Instant now = Instant.now();

  private boolean unavailable;
  private ListAppender<ILoggingEvent> logs;

  @BeforeAll
  static void keys() throws Exception {
    gateway = new TestGateway();
    keys =
        JwkSet.parse(
            gateway.jwks(TestGateway.EC_KID, TestGateway.RSA_KID).getBytes(StandardCharsets.UTF_8));
  }

  @BeforeEach
  void attach() {
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(TokenVerifier.class)).addAppender(logs);
  }

  @AfterEach
  void detach() {
    ((Logger) LoggerFactory.getLogger(TokenVerifier.class)).detachAppender(logs);
  }

  private TokenVerifier verifier(@Nullable String labelClaim) {
    GatewaySettings settings =
        new GatewaySettings(
            ISS,
            AUD,
            URI.create("https://gateway.test/jwks.json"),
            "roles",
            "ofc:publish",
            labelClaim,
            Duration.ofHours(1));
    return new TokenVerifier(
        settings,
        (kid, alg) -> {
          if (unavailable) {
            return new JwksCache.Lookup(JwksCache.Status.UNAVAILABLE, List.of());
          }
          var found = keys.find(kid, alg);
          return found.isEmpty()
              ? new JwksCache.Lookup(JwksCache.Status.UNKNOWN_KID, List.of())
              : new JwksCache.Lookup(JwksCache.Status.FOUND, found);
        });
  }

  private static Map<String, Object> claims() {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, "user-123");
    claims.put("roles", List.of("other", "ofc:publish"));
    claims.put("name", "Example Lab");
    claims.put("email", "not-read@example.org");
    return claims;
  }

  private Caller verify(String token) throws Exception {
    return verifier("name").verify(token, now);
  }

  private void assertRejected(String token, String check) {
    assertThatThrownBy(() -> verify(token))
        .isInstanceOfSatisfying(
            TokenRejectedException.class, e -> assertThat(e.check()).isEqualTo(check));
  }

  @Test
  void acceptsEs256AndRs256Tokens() throws Exception {
    assertThat(verify(gateway.es256(claims())))
        .isEqualTo(new Caller("user-123", true, "Example Lab"));
    assertThat(verify(gateway.rs256(claims())))
        .isEqualTo(new Caller("user-123", true, "Example Lab"));
  }

  @Test
  void theRoleClaimDecidesThePublisherRole() throws Exception {
    Map<String, Object> claims = claims();
    claims.put("roles", "ofc:publish");
    assertThat(verify(gateway.es256(claims)).publisher()).isTrue();
    claims.put("roles", List.of("ofc:read"));
    assertThat(verify(gateway.es256(claims)).publisher()).isFalse();
    claims.put("roles", List.of(1, Map.of("x", "ofc:publish")));
    assertThat(verify(gateway.es256(claims)).publisher()).isFalse();
    claims.put("roles", 42);
    assertThat(verify(gateway.es256(claims)).publisher()).isFalse();
    claims.remove("roles");
    assertThat(verify(gateway.es256(claims)).publisher()).isFalse();
  }

  @Test
  void readsTheLabelOnlyWhenConfiguredAndValid() throws Exception {
    Map<String, Object> claims = claims();
    assertThat(verifier(null).verify(gateway.es256(claims), now).label()).isNull();

    claims.remove("name");
    assertThat(verify(gateway.es256(claims)).label()).isNull();
    assertThat(logs.list).isEmpty();

    for (Object invalid : new Object[] {"", "x".repeat(129), "bad\u0007label", 7, List.of("a")}) {
      claims.put("name", invalid);
      Caller caller = verify(gateway.es256(claims));
      assertThat(caller.label()).isNull();
      assertThat(caller.sub()).isEqualTo("user-123");
    }
    assertThat(logs.list)
        .extracting(LogEvents::text)
        .hasSize(5)
        .allMatch(m -> m.equals("gateway.label_invalid claim=name"));
  }

  @Test
  void refusesUnsafeHeaders() {
    for (String member : new String[] {"crit", "jku", "jwk", "x5u", "x5c"}) {
      Map<String, Object> header = TestGateway.header("ES256", TestGateway.EC_KID);
      header.put(member, member.equals("crit") ? List.of("exp") : "x");
      assertRejected(gateway.token(header, claims()), "forbidden_header");
    }
    // Other header members are ignored
    Map<String, Object> header = TestGateway.header("ES256", TestGateway.EC_KID);
    header.put("cty", "JWT");
    header.put("x-extra", 1);
    assertThat(gateway.token(header, claims()))
        .satisfies(t -> assertThat(verify(t).sub()).isEqualTo("user-123"));
  }

  @Test
  void refusesOtherAlgorithmsAndKeys() {
    assertRejected(gateway.token(TestGateway.header("none", TestGateway.EC_KID), claims()), "alg");
    assertRejected(gateway.token(TestGateway.header("HS256", TestGateway.EC_KID), claims()), "alg");
    assertRejected(gateway.token(TestGateway.header("ES384", TestGateway.EC_KID), claims()), "alg");
    assertRejected(gateway.token(TestGateway.header("ES256", null), claims()), "kid");
    assertRejected(gateway.token(TestGateway.header("ES256", ""), claims()), "kid");
    assertRejected(gateway.token(TestGateway.header("ES256", "unknown"), claims()), "kid_unknown");
    // The EC kid with RS256: no RSA key under that kid
    assertRejected(
        gateway.token(TestGateway.header("RS256", TestGateway.EC_KID), claims()), "kid_unknown");
  }

  @Test
  void refusesBadSignatures() {
    String token = gateway.es256(claims());
    String[] parts = token.split("\\.", -1);
    String otherPayload = gateway.es256(Map.of("sub", "x")).split("\\.", -1)[1];
    assertRejected(parts[0] + "." + otherPayload + "." + parts[2], "signature");
    assertRejected(parts[0] + "." + parts[1] + ".AAAA", "signature");
    String[] rs = gateway.rs256(claims()).split("\\.", -1);
    assertRejected(rs[0] + "." + rs[1] + ".AAAA", "signature");
    // A signature of the RSA key presented as ES256 with the EC kid
    assertRejected(parts[0] + "." + parts[1] + "." + rs[2], "signature");
  }

  @Test
  void refusesMalformedTokens() {
    String valid = gateway.es256(claims());
    assertRejected("abc", "malformed");
    assertRejected("a.b.c.d", "malformed");
    assertRejected(valid + "=", "malformed");
    assertRejected("!!!." + valid.substring(valid.indexOf('.') + 1), "malformed");
    assertRejected(gateway.rawToken("ES256", "[1]", "{}"), "malformed");
    assertRejected(
        gateway.rawToken(
            "ES256", "{\"alg\":\"ES256\",\"alg\":\"ES256\",\"kid\":\"test-es256\"}", "{}"),
        "malformed");
    assertRejected(
        gateway.rawToken("ES256", "{\"alg\":\"ES256\",\"kid\":\"test-es256\"}", "not json"),
        "malformed");
    assertRejected(
        gateway.rawToken("ES256", "{\"alg\":\"ES256\",\"kid\":\"test-es256\"}", "{\"sub\":1} x"),
        "malformed");
  }

  @Test
  void checksIssuerAndAudience() {
    Map<String, Object> claims = claims();
    claims.put("iss", "https://other.test/");
    assertRejected(gateway.es256(claims), "iss");
    claims.remove("iss");
    assertRejected(gateway.es256(claims), "iss");

    claims = claims();
    claims.put("aud", "other");
    assertRejected(gateway.es256(claims), "aud");
    claims.put("aud", List.of("a", "b"));
    assertRejected(gateway.es256(claims), "aud");
    claims.remove("aud");
    assertRejected(gateway.es256(claims), "aud");
  }

  @Test
  void acceptsAnAudienceArrayContainingTheAudience() throws Exception {
    Map<String, Object> claims = claims();
    claims.put("aud", List.of("other", AUD));
    assertThat(verify(gateway.es256(claims)).sub()).isEqualTo("user-123");
  }

  @Test
  void checksExpiryAndNotBeforeWith60SecondsTolerance() throws Exception {
    long seconds = now.getEpochSecond();
    Map<String, Object> claims = claims();
    claims.put("exp", seconds - 50);
    assertThat(verify(gateway.es256(claims)).sub()).isEqualTo("user-123");
    claims.put("exp", seconds - 61);
    assertRejected(gateway.es256(claims), "exp");
    claims.put("exp", "tomorrow");
    assertRejected(gateway.es256(claims), "exp");
    claims.remove("exp");
    assertRejected(gateway.es256(claims), "exp");

    claims = claims();
    claims.put("nbf", seconds + 50);
    assertThat(verify(gateway.es256(claims)).sub()).isEqualTo("user-123");
    claims.put("nbf", seconds + 61);
    assertRejected(gateway.es256(claims), "nbf");
    claims.put("nbf", "now");
    assertRejected(gateway.es256(claims), "nbf");
    claims.put("nbf", seconds - 10.5);
    assertThat(verify(gateway.es256(claims)).sub()).isEqualTo("user-123");
  }

  @Test
  void checksTheSub() throws Exception {
    Map<String, Object> claims = claims();
    for (Object invalid : new Object[] {"", "x".repeat(256), "erased:1234", 42}) {
      claims.put("sub", invalid);
      assertRejected(gateway.es256(claims), "sub");
    }
    claims.remove("sub");
    assertRejected(gateway.es256(claims), "sub");

    // EC-3: non-ASCII, kept exactly
    claims.put("sub", "Ünïcödé-ß-ẞ");
    assertThat(verify(gateway.es256(claims)).sub()).isEqualTo("Ünïcödé-ß-ẞ");
    claims.put("sub", "x".repeat(255));
    assertThat(verify(gateway.es256(claims)).sub()).hasSize(255);
  }

  @Test
  void withoutUsableKeysTheTokenCannotBeChecked() {
    unavailable = true;
    assertThatThrownBy(() -> verify(gateway.es256(claims())))
        .isInstanceOf(JwksUnavailableException.class);
  }

  @Test
  void theCallerHidesTheSubInItsTextForm() {
    Caller caller = new Caller("private-sub", true, "Lab");
    assertThat(caller.toString()).doesNotContain("private-sub");
    assertThat(caller.asPublisher().sub()).isEqualTo("private-sub");
  }
}
