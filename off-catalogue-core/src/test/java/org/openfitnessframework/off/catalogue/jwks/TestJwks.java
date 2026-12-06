package org.openfitnessframework.off.catalogue.jwks;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;

/** Keys generated at test time and their public JWK form. Never committed key material. */
public final class TestJwks {

  private TestJwks() {}

  public static KeyPair ec() throws GeneralSecurityException {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    return generator.generateKeyPair();
  }

  public static KeyPair rsa(int bits) throws GeneralSecurityException {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(bits);
    return generator.generateKeyPair();
  }

  public static String b64(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static byte[] unsigned(BigInteger value, int length) {
    byte[] bytes = value.toByteArray();
    if (bytes.length == length) {
      return bytes;
    }
    if (bytes.length > length) {
      return Arrays.copyOfRange(bytes, bytes.length - length, bytes.length);
    }
    byte[] padded = new byte[length];
    System.arraycopy(bytes, 0, padded, length - bytes.length, bytes.length);
    return padded;
  }

  /** The public JWK of a P-256 key. */
  public static String ecJwk(ECPublicKey key, String kid) {
    return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"kid\":\""
        + kid
        + "\",\"x\":\""
        + b64(unsigned(key.getW().getAffineX(), 32))
        + "\",\"y\":\""
        + b64(unsigned(key.getW().getAffineY(), 32))
        + "\"}";
  }

  /** The public JWK of an RSA key. */
  public static String rsaJwk(RSAPublicKey key, String kid) {
    byte[] n = key.getModulus().toByteArray();
    if (n[0] == 0) {
      n = Arrays.copyOfRange(n, 1, n.length);
    }
    return "{\"kty\":\"RSA\",\"kid\":\""
        + kid
        + "\",\"n\":\""
        + b64(n)
        + "\",\"e\":\""
        + b64(key.getPublicExponent().toByteArray())
        + "\"}";
  }

  public static String set(String... jwks) {
    return "{\"keys\":[" + String.join(",", jwks) + "]}";
  }
}
