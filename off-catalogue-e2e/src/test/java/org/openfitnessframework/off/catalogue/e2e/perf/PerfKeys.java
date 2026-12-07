package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.openfitnessframework.off.catalogue.ingest.TestReports;

/**
 * The issuer keys of the data set and ES256 signatures with them, all derived at run time from the
 * data set seed (AC-4: the same seed gives the same bytes). Throwaway test keys: nothing here is
 * committed key material, and the keys exist only in the memory of a run.
 */
final class PerfKeys {

  private static final ThreadLocal<Signature> SIGNATURE =
      ThreadLocal.withInitial(() -> {
        try {
          return Signature.getInstance("SHA256withECDSAinP1363Format");
        } catch (GeneralSecurityException e) {
          throw new IllegalStateException(e);
        }
      });

  private PerfKeys() {}

  /**
   * The P-256 key of an issuer, derived from the seed and a name.
   *
   * @param seed the data set seed
   * @param name e.g. {@code issuer-17}
   * @param kid the key id (an HTTPS URI)
   * @return the key
   */
  static TestReports.IssuerKey issuerKey(long seed, String name, String kid) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(
          new ECGenParameterSpec("secp256r1"),
          new DeterministicRandom("off-catalogue-perf/" + seed + "/" + name));
      KeyPair pair = generator.generateKeyPair();
      return new TestReports.IssuerKey(kid, pair);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * A compact JWS with the OFF header and an ES256 signature whose nonce is derived from the key's
   * id and the signing input: the same key and payload give the same bytes.
   *
   * @param key the signing key
   * @param payload the payload bytes
   * @return the JWS as ASCII bytes
   */
  static byte[] sign(TestReports.IssuerKey key, byte[] payload) {
    String header =
        "{\"alg\":\"ES256\",\"typ\":\"vc+jwt\",\"cty\":\"vc\",\"kid\":\"" + key.kid() + "\"}";
    Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
    String input =
        b64.encodeToString(header.getBytes(StandardCharsets.UTF_8))
            + "."
            + b64.encodeToString(payload);
    byte[] ascii = input.getBytes(StandardCharsets.US_ASCII);
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      md.update(key.kid().getBytes(StandardCharsets.UTF_8));
      md.update((byte) 0);
      md.update(ascii);
      Signature signature = SIGNATURE.get();
      signature.initSign(key.pair().getPrivate(), new DeterministicRandom(md.digest()));
      signature.update(ascii);
      return (input + "." + b64.encodeToString(signature.sign()))
          .getBytes(StandardCharsets.US_ASCII);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
