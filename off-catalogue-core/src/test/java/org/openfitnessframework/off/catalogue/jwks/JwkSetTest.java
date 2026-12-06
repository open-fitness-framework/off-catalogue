package org.openfitnessframework.off.catalogue.jwks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class JwkSetTest {

  private static KeyPair ec;
  private static KeyPair rsa;
  private static KeyPair smallRsa;

  @BeforeAll
  static void keys() throws Exception {
    ec = TestJwks.ec();
    rsa = TestJwks.rsa(2048);
    smallRsa = TestJwks.rsa(1024);
  }

  private static JwkSet parse(String json) throws InvalidJwksException {
    return JwkSet.parse(json.getBytes(StandardCharsets.UTF_8));
  }

  private static String ecJwk(String kid) {
    return TestJwks.ecJwk((ECPublicKey) ec.getPublic(), kid);
  }

  private static String rsaJwk(String kid) {
    return TestJwks.rsaJwk((RSAPublicKey) rsa.getPublic(), kid);
  }

  @Test
  void issuerModeRefusesTwoKeysWithTheSameKid() throws Exception {
    byte[] doubled = TestJwks.set(ecJwk("k"), rsaJwk("k")).getBytes(StandardCharsets.UTF_8);
    // The gateway JWKS keeps its lenient rule
    assertThat(JwkSet.parse(doubled).keys()).hasSize(2);
    assertThatThrownBy(() -> JwkSet.parse(doubled, true))
        .isInstanceOf(InvalidJwksException.class)
        .hasMessage("two keys with the same kid");
    assertThat(
            JwkSet.parse(
                    TestJwks.set(ecJwk("a"), rsaJwk("b")).getBytes(StandardCharsets.UTF_8), true)
                .keys())
        .hasSize(2);
  }

  @Test
  void usesPublicP256AndRsaKeys() throws Exception {
    JwkSet set = parse(TestJwks.set(ecJwk("e1"), rsaJwk("r1")));

    assertThat(set.find("e1", JwkSet.ES256)).containsExactly(ec.getPublic());
    assertThat(set.find("r1", JwkSet.RS256)).containsExactly(rsa.getPublic());
    assertThat(set.find("e1", JwkSet.RS256)).isEmpty();
    assertThat(set.find("unknown", JwkSet.ES256)).isEmpty();
    assertThat(set.hasKid("r1")).isTrue();
    assertThat(set.hasKid("x")).isFalse();
  }

  @Test
  void skipsKeysItCannotUse() throws Exception {
    String smallRsaJwk = TestJwks.rsaJwk((RSAPublicKey) smallRsa.getPublic(), "small");
    String p384 = ecJwk("p384").replace("P-256", "P-384");
    String okp = "{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"kid\":\"okp\",\"x\":\"AA\"}";
    String noKid = ecJwk("x").replace("\"kid\":\"x\",", "");
    String encryption = ecJwk("enc").replace("{", "{\"use\":\"enc\",");
    String wrongAlg = ecJwk("alg").replace("{", "{\"alg\":\"RS256\",");
    String rightAlg = ecJwk("ok-alg").replace("{", "{\"alg\":\"ES256\",\"use\":\"sig\",");
    String ops = ecJwk("ops").replace("{", "{\"key_ops\":[\"encrypt\"],");
    String verifyOps = ecJwk("vops").replace("{", "{\"key_ops\":[\"verify\"],");
    String offCurve =
        ecJwk("off")
            .replaceFirst("\"y\":\"[^\"]+\"", "\"y\":\"" + TestJwks.b64(new byte[32]) + "\"");
    String badBase64 = ecJwk("b64").replaceFirst("\"x\":\"", "\"x\":\"=");
    String evenExponent = rsaJwk("even").replaceFirst("\"e\":\"[^\"]+\"", "\"e\":\"Ag\"");

    JwkSet set =
        parse(
            TestJwks.set(
                smallRsaJwk,
                p384,
                okp,
                noKid,
                encryption,
                wrongAlg,
                rightAlg,
                ops,
                verifyOps,
                offCurve,
                badBase64,
                evenExponent));

    assertThat(set.keys()).extracting(JwkSet.Key::kid).containsExactlyInAnyOrder("ok-alg", "vops");
  }

  @Test
  void refusesDocumentsAsAWhole() {
    String privateEc = ecJwk("p").replace("{", "{\"d\":\"AAAA\",");
    String privateRsa = rsaJwk("q").replace("{", "{\"p\":\"AAAA\",");
    for (String json :
        new String[] {
          "[]",
          "{}",
          "{\"keys\":{}}",
          "{\"keys\":[1]}",
          "not json",
          "{\"keys\":[]} trailing",
          "{\"keys\":[],\"keys\":[]}",
          TestJwks.set(ecJwk("ok"), privateEc),
          TestJwks.set(privateRsa),
          TestJwks.set("{\"kty\":\"oct\",\"kid\":\"s\",\"k\":\"c2VjcmV0\"}")
        }) {
      assertThatThrownBy(() -> parse(json)).as(json).isInstanceOf(InvalidJwksException.class);
    }
  }

  @Test
  void decodesStrictBase64Url() {
    assertThat(Base64Url.decode("AQID"))
        .hasValueSatisfying(b -> assertThat(b).containsExactly(1, 2, 3));
    assertThat(Base64Url.decode("")).hasValueSatisfying(b -> assertThat(b).isEmpty());
    assertThat(Base64Url.decode("AQ==")).isEmpty();
    assertThat(Base64Url.decode("A+/B")).isEmpty();
    assertThat(Base64Url.decode("A")).isEmpty();
    // Non-canonical trailing bits
    assertThat(Base64Url.decode("AR")).isEmpty();
    assertThat(Base64Url.decode("AQ")).isPresent();
  }
}
