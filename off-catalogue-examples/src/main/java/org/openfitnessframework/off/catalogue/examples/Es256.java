package org.openfitnessframework.off.catalogue.examples;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ES256 (ECDSA on P-256 with SHA-256, signature as {@code r || s}). {@link #signDeterministic}
 * computes the nonce as RFC 6979 §3.2 prescribes and does the curve arithmetic itself, because the
 * JDK signs with random nonces only: the example reports must get exactly the bytes their pinned
 * digests expect. Every deterministic signature is checked with the JDK's verifier. Test code: no
 * protection against timing side channels.
 */
public final class Es256 {

  private static final BigInteger P =
      new BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
  private static final BigInteger A = P.subtract(BigInteger.valueOf(3));
  private static final BigInteger N =
      new BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);
  private static final BigInteger GX =
      new BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16);
  private static final BigInteger GY =
      new BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16);
  private static final Point G = new Point(GX, GY);

  private Es256() {}

  /** The JDK's parameters of P-256. */
  public static ECParameterSpec p256() {
    try {
      AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
      parameters.init(new ECGenParameterSpec("secp256r1"));
      return parameters.getParameterSpec(ECParameterSpec.class);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("P-256 is not available", e);
    }
  }

  /** The public key of the coordinates. */
  public static ECPublicKey publicKey(BigInteger x, BigInteger y) {
    try {
      return (ECPublicKey)
          KeyFactory.getInstance("EC")
              .generatePublic(new ECPublicKeySpec(new ECPoint(x, y), p256()));
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException("not a P-256 public key", e);
    }
  }

  /** The public point {@code d × G}. */
  public static BigInteger[] publicPoint(BigInteger d) {
    Point q = multiply(G, d);
    return new BigInteger[] {q.x, q.y};
  }

  /** A deterministic ES256 signature (RFC 6979 with HMAC-SHA-256) of the message. */
  public static byte[] signDeterministic(BigInteger d, byte[] message) {
    if (d.signum() <= 0 || d.compareTo(N) >= 0) {
      throw new IllegalArgumentException("private scalar out of range");
    }
    byte[] h1 = sha256(message);
    BigInteger e = new BigInteger(1, h1);
    byte[] x = bytes(d);
    byte[] h = bytes(e.mod(N));
    byte[] v = new byte[32];
    Arrays.fill(v, (byte) 0x01);
    byte[] k = new byte[32];
    k = hmac(k, v, new byte[] {0x00}, x, h);
    v = hmac(k, v);
    k = hmac(k, v, new byte[] {0x01}, x, h);
    v = hmac(k, v);
    while (true) {
      v = hmac(k, v);
      BigInteger nonce = new BigInteger(1, v);
      if (nonce.signum() > 0 && nonce.compareTo(N) < 0) {
        BigInteger r = multiply(G, nonce).x.mod(N);
        if (r.signum() != 0) {
          BigInteger s = nonce.modInverse(N).multiply(e.add(r.multiply(d))).mod(N);
          if (s.signum() != 0) {
            byte[] signature = new byte[64];
            System.arraycopy(bytes(r), 0, signature, 0, 32);
            System.arraycopy(bytes(s), 0, signature, 32, 32);
            return signature;
          }
        }
      }
      k = hmac(k, v, new byte[] {0x00});
      v = hmac(k, v);
    }
  }

  /** An ES256 signature with the JDK (random nonce), e.g. for gateway tokens. */
  public static byte[] sign(PrivateKey key, byte[] message) {
    try {
      Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
      signer.initSign(key);
      signer.update(message);
      return signer.sign();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("cannot sign", e);
    }
  }

  /** Checks an ES256 signature ({@code r || s}) with the JDK. */
  public static boolean verify(ECPublicKey key, byte[] message, byte[] signature) {
    try {
      Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
      verifier.initVerify(key);
      verifier.update(message);
      return verifier.verify(signature);
    } catch (GeneralSecurityException e) {
      return false;
    }
  }

  /**
   * A compact JWS with the header members of the specification's example build ({@code alg}, {@code
   * cty}, {@code kid}, {@code typ}) in JCS form and the JCS form of the payload, signed
   * deterministically.
   */
  public static byte[] compactJws(BigInteger d, String kid, Object payload) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "ES256");
    header.put("cty", "vc");
    header.put("kid", kid);
    header.put("typ", "vc+jwt");
    String input = b64(Jcs.canonical(header)) + "." + b64(Jcs.canonical(payload));
    byte[] signature = signDeterministic(d, input.getBytes(StandardCharsets.US_ASCII));
    BigInteger[] q = publicPoint(d);
    if (!verify(publicKey(q[0], q[1]), input.getBytes(StandardCharsets.US_ASCII), signature)) {
      throw new IllegalStateException("the JDK does not accept the signature for " + kid);
    }
    return (input + "." + b64(signature)).getBytes(StandardCharsets.US_ASCII);
  }

  /** Base64url without padding. */
  public static String b64(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  /** The unsigned big-endian value of base64url text. */
  public static BigInteger unsigned(String base64url) {
    return new BigInteger(1, Base64.getUrlDecoder().decode(base64url));
  }

  /** A 32-byte big-endian coordinate or scalar. */
  public static byte[] bytes(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] out = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, out, 32 - length, length);
    return out;
  }

  static byte[] sha256(byte[] data) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(data);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private static byte[] hmac(byte[] key, byte[]... parts) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      for (byte[] part : parts) {
        mac.update(part);
      }
      return mac.doFinal();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA-256 is not available", e);
    }
  }

  // Affine arithmetic on P-256; the point at infinity is INFINITY ((0, 0) is not on the curve).

  private static final Point INFINITY = new Point(BigInteger.ZERO, BigInteger.ZERO);

  private record Point(BigInteger x, BigInteger y) {}

  private static Point multiply(Point point, BigInteger scalar) {
    Point result = INFINITY;
    for (int i = scalar.bitLength() - 1; i >= 0; i--) {
      result = add(result, result);
      if (scalar.testBit(i)) {
        result = add(result, point);
      }
    }
    return result;
  }

  private static Point add(Point a, Point b) {
    if (a.equals(INFINITY)) {
      return b;
    }
    if (b.equals(INFINITY)) {
      return a;
    }
    BigInteger lambda;
    if (a.x.equals(b.x)) {
      if (!a.y.equals(b.y) || a.y.signum() == 0) {
        return INFINITY;
      }
      lambda =
          a.x
              .pow(2)
              .multiply(BigInteger.valueOf(3))
              .add(A)
              .multiply(a.y.shiftLeft(1).modInverse(P))
              .mod(P);
    } else {
      lambda = b.y.subtract(a.y).multiply(b.x.subtract(a.x).modInverse(P)).mod(P);
    }
    BigInteger x = lambda.pow(2).subtract(a.x).subtract(b.x).mod(P);
    BigInteger y = lambda.multiply(a.x.subtract(x)).subtract(a.y).mod(P);
    return new Point(x, y);
  }
}
