package org.openfitnessframework.off.catalogue.search;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The opaque keyset cursor of the definitions list: id, storage time (microseconds) and digest of
 * the last item of the previous page and a fingerprint of the filters, base64url-encoded.
 *
 * @param id the id of the last item
 * @param storedAt the storage time of the last item
 * @param digest the digest of the last item
 */
record DefinitionCursor(String id, Instant storedAt, Sha256 digest) {

  private static final String VERSION = "d1";

  /** Encodes the cursor for a filter fingerprint. */
  String encode(String fingerprint) {
    long micros = storedAt.getEpochSecond() * 1_000_000L + storedAt.getNano() / 1_000;
    String plain = VERSION + "." + micros + "." + digest.hex() + "." + fingerprint + "." + id;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Decodes a cursor.
   *
   * @param cursor the cursor
   * @param fingerprint the fingerprint of the filters of this request
   * @return the position after which the page starts
   * @throws InvalidSearchCursorException if it is malformed or was made for other filters
   */
  static DefinitionCursor decode(String cursor, String fingerprint) {
    try {
      String plain =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor)))
              .toString();
      String[] parts = plain.split("\\.", 5);
      if (parts.length != 5
          || !VERSION.equals(parts[0])
          || !parts[1].matches("-?[0-9]{1,18}")
          || !Sha256.isValid(parts[2])
          || !fingerprint.equals(parts[3])
          || parts[4].isEmpty()
          || parts[4].indexOf('\0') >= 0) {
        throw new InvalidSearchCursorException();
      }
      long micros = Long.parseLong(parts[1]);
      Instant at =
          Instant.ofEpochSecond(
              Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
      return new DefinitionCursor(parts[4], at, new Sha256(parts[2]));
    } catch (IllegalArgumentException | DateTimeException | CharacterCodingException e) {
      throw new InvalidSearchCursorException();
    }
  }
}
