package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** ES256 with RFC 6979 nonces: deterministic, and accepted by the JDK's verifier. */
class Es256Test {

  private static KeyPair generate() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    return generator.generateKeyPair();
  }

  @Test
  void deterministicSignaturesWithAKeyGeneratedNowVerifyWithTheJdk() throws Exception {
    KeyPair pair = generate();
    BigInteger d = ((ECPrivateKey) pair.getPrivate()).getS();
    ECPublicKey pub = (ECPublicKey) pair.getPublic();
    byte[] message = "sample".getBytes(StandardCharsets.UTF_8);
    byte[] first = Es256.signDeterministic(d, message);
    assertThat(first).hasSize(64).isEqualTo(Es256.signDeterministic(d, message));
    assertThat(Es256.verify(pub, message, first)).isTrue();
    assertThat(Es256.verify(pub, "other".getBytes(StandardCharsets.UTF_8), first)).isFalse();
    assertThat(Es256.signDeterministic(d, "other".getBytes(StandardCharsets.UTF_8)))
        .isNotEqualTo(first);
    BigInteger[] q = Es256.publicPoint(d);
    assertThat(q[0]).isEqualTo(pub.getW().getAffineX());
    assertThat(q[1]).isEqualTo(pub.getW().getAffineY());
    assertThat(Es256.publicKey(q[0], q[1])).isEqualTo(pub);
  }

  @Test
  void randomSignaturesVerify() throws Exception {
    KeyPair pair = generate();
    byte[] message = "token".getBytes(StandardCharsets.UTF_8);
    byte[] signature = Es256.sign(pair.getPrivate(), message);
    assertThat(Es256.verify((ECPublicKey) pair.getPublic(), message, signature)).isTrue();
    assertThat(Es256.verify((ECPublicKey) pair.getPublic(), message, new byte[3])).isFalse();
  }

  @Test
  void compactJwsHasTheHeaderOfTheSpecificationBuild() throws Exception {
    BigInteger d = ((ECPrivateKey) generate().getPrivate()).getS();
    String jws =
        new String(
            Es256.compactJws(d, "https://issuer.example/#k", Map.of("b", 1, "a", "x")),
            StandardCharsets.US_ASCII);
    String[] parts = jws.split("\\.");
    assertThat(parts).hasSize(3);
    Base64.Decoder decoder = Base64.getUrlDecoder();
    assertThat(new String(decoder.decode(parts[0]), StandardCharsets.UTF_8))
        .isEqualTo(
            "{\"alg\":\"ES256\",\"cty\":\"vc\",\"kid\":\"https://issuer.example/#k\",\"typ\":\"vc+jwt\"}");
    assertThat(new String(decoder.decode(parts[1]), StandardCharsets.UTF_8))
        .isEqualTo("{\"a\":\"x\",\"b\":1}");
  }

  @Test
  void refusesScalarsOutOfRange() {
    assertThatThrownBy(() -> Es256.signDeterministic(BigInteger.ZERO, new byte[1]))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void bytesAreLeftPaddedTo32() {
    assertThat(Es256.bytes(BigInteger.ONE)).hasSize(32).endsWith(1);
    assertThat(Es256.unsigned(Es256.b64(Es256.bytes(BigInteger.TEN)))).isEqualTo(BigInteger.TEN);
  }
}
