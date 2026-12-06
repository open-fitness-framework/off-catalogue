package org.openfitnessframework.off.catalogue.jwks;

import java.util.Base64;
import java.util.Optional;

/** Strict base64url (RFC 4648 section 5) without padding, as JOSE uses it. */
public final class Base64Url {

  private Base64Url() {}

  /**
   * Decodes a value that has only base64url characters and no padding.
   *
   * @param value the encoded value
   * @return the bytes, or empty if the value is not strict base64url
   */
  public static Optional<byte[]> decode(String value) {
    if (value.length() % 4 == 1) {
      return Optional.empty();
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      boolean ok =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_';
      if (!ok) {
        return Optional.empty();
      }
    }
    try {
      byte[] bytes = Base64.getUrlDecoder().decode(value);
      // Non-canonical trailing bits would let two strings stand for the same bytes
      if (!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(value)) {
        return Optional.empty();
      }
      return Optional.of(bytes);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
