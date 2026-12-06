package org.openfitnessframework.off.catalogue.store;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * A SHA-256 digest as 64 lowercase hexadecimal characters, the format of the specification.
 *
 * @param hex the digest, exactly 64 lowercase hexadecimal characters
 */
public record Sha256(String hex) {

  /** The algorithm name of the specification ({@code digest.algorithm}). */
  public static final String ALGORITHM = "sha-256";

  private static final int HEX_LENGTH = 64;

  /**
   * Creates a digest.
   *
   * @throws IllegalArgumentException if {@code hex} is not 64 lowercase hexadecimal characters
   */
  public Sha256 {
    if (!isValid(hex)) {
      throw new IllegalArgumentException("Not a SHA-256 digest in lowercase hexadecimal.");
    }
  }

  /**
   * Checks the format without creating a digest.
   *
   * @param value the candidate
   * @return true if it is exactly 64 lowercase hexadecimal characters
   */
  public static boolean isValid(String value) {
    if (value.length() != HEX_LENGTH) {
      return false;
    }
    for (int i = 0; i < HEX_LENGTH; i++) {
      char c = value.charAt(i);
      if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
        return false;
      }
    }
    return true;
  }

  /**
   * Parses a digest.
   *
   * @param value the candidate
   * @return the digest, or empty if the format is wrong
   */
  public static Optional<Sha256> parse(String value) {
    return isValid(value) ? Optional.of(new Sha256(value)) : Optional.empty();
  }

  /**
   * Wraps the raw output of a SHA-256 {@link MessageDigest}.
   *
   * @param bytes 32 bytes
   * @return the digest
   */
  public static Sha256 ofBytes(byte[] bytes) {
    if (bytes.length != 32) {
      throw new IllegalArgumentException("A SHA-256 digest has 32 bytes.");
    }
    return new Sha256(HexFormat.of().formatHex(bytes));
  }

  /**
   * Computes the digest of a byte array.
   *
   * @param content the bytes
   * @return their SHA-256 digest
   */
  public static Sha256 of(byte[] content) {
    return ofBytes(newMessageDigest().digest(content));
  }

  /**
   * A new SHA-256 message digest.
   *
   * @return the digest engine
   */
  public static MessageDigest newMessageDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JVM provides SHA-256.", e);
    }
  }

  /**
   * The raw 32 bytes.
   *
   * @return a new array
   */
  public byte[] bytes() {
    return HexFormat.of().parseHex(hex);
  }

  /**
   * The digest in standard base64, as used by {@code Repr-Digest} (RFC 9530).
   *
   * @return base64 with padding
   */
  public String base64() {
    return Base64.getEncoder().encodeToString(bytes());
  }

  /**
   * The key of the blob in a blob store.
   *
   * @return {@code sha256/<hex>}
   */
  public String blobKey() {
    return "sha256/" + hex;
  }

  @Override
  public String toString() {
    return hex;
  }
}
