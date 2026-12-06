package org.openfitnessframework.off.catalogue.issuer;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The opaque cursor of the directory: the last issuer of the previous page and a fingerprint of the
 * filter, base64url-encoded. Callers treat it as opaque.
 */
final class IssuerCursor {

  private static final String VERSION = "i1";
  private static final int FINGERPRINT_BYTES = 8;

  private IssuerCursor() {}

  /** Encodes the cursor after an issuer for a filter. */
  static String encode(String lastIssuer, IssuerFilter filter) {
    String plain = VERSION + "." + fingerprint(filter) + "." + lastIssuer;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Decodes a cursor.
   *
   * @return the last issuer of the previous page
   * @throws InvalidIssuerCursorException if it is malformed or was made for another filter
   */
  static String decode(String cursor, IssuerFilter filter) {
    String plain;
    try {
      plain =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor)))
              .toString();
    } catch (IllegalArgumentException | CharacterCodingException e) {
      throw new InvalidIssuerCursorException();
    }
    String[] parts = plain.split("\\.", 3);
    if (parts.length != 3
        || !VERSION.equals(parts[0])
        || !fingerprint(filter).equals(parts[1])
        || parts[2].isEmpty()
        || parts[2].indexOf('\0') >= 0) {
      throw new InvalidIssuerCursorException();
    }
    return parts[2];
  }

  private static String fingerprint(IssuerFilter filter) {
    MessageDigest md = Sha256.newMessageDigest();
    md.update(filter.kind().name().getBytes(StandardCharsets.US_ASCII));
    String value = filter.value();
    if (value != null) {
      md.update((byte) 0);
      md.update(value.getBytes(StandardCharsets.UTF_8));
    }
    return HexFormat.of().formatHex(md.digest(), 0, FINGERPRINT_BYTES);
  }
}
