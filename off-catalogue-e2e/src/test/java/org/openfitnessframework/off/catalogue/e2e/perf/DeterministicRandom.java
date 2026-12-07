package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.SecureRandomSpi;

/**
 * A {@link SecureRandom} whose bytes are SHA-256 of a seed and a counter: the same seed gives the
 * same bytes. Used only to derive the run's throwaway test keys and ECDSA nonces from the data set
 * seed, so that the same seed gives byte-identical signed reports (AC-4). Never use it for real
 * keys.
 */
final class DeterministicRandom extends SecureRandom {

  private static final long serialVersionUID = 1L;

  DeterministicRandom(byte[] seed) {
    super(new Spi(seed), null);
  }

  DeterministicRandom(String seed) {
    this(seed.getBytes(StandardCharsets.UTF_8));
  }

  private static final class Spi extends SecureRandomSpi {
    private static final long serialVersionUID = 1L;

    private final byte[] seed;
    private long counter;
    private byte[] block = new byte[0];
    private int used;

    Spi(byte[] seed) {
      this.seed = seed.clone();
    }

    @Override
    protected void engineSetSeed(byte[] more) {
      // Deterministic: an added seed is ignored on purpose
    }

    @Override
    protected void engineNextBytes(byte[] bytes) {
      for (int i = 0; i < bytes.length; i++) {
        if (used == block.length) {
          block = next();
          used = 0;
        }
        bytes[i] = block[used++];
      }
    }

    @Override
    protected byte[] engineGenerateSeed(int numBytes) {
      byte[] bytes = new byte[numBytes];
      engineNextBytes(bytes);
      return bytes;
    }

    private byte[] next() {
      try {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(seed);
        long c = counter++;
        for (int i = 0; i < 8; i++) {
          md.update((byte) (c >>> (8 * i)));
        }
        return md.digest();
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
