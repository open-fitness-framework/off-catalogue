package org.openfitnessframework.off.catalogue.search;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The opaque keyset cursor of a search: storage time (microseconds) and digest of the last item of
 * the previous page and a fingerprint of the filters, base64url-encoded. Callers treat it as
 * opaque.
 *
 * @param storedAt the storage time of the last item
 * @param digest the digest of the last item
 */
record SearchCursor(Instant storedAt, Sha256 digest) {

  private static final String VERSION = "s1";

  /** Encodes the cursor for a filter fingerprint. */
  String encode(String fingerprint) {
    long micros = storedAt.getEpochSecond() * 1_000_000L + storedAt.getNano() / 1_000;
    String plain = VERSION + "." + micros + "." + digest.hex() + "." + fingerprint;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
  }

  /**
   * Decodes a cursor.
   *
   * @param cursor the cursor
   * @param fingerprint the fingerprint of the filters of this request
   * @return the position after which the page starts
   * @throws InvalidSearchCursorException if it is malformed or was made for other filters
   */
  static SearchCursor decode(String cursor, String fingerprint) {
    try {
      String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
      String[] parts = plain.split("\\.", -1);
      if (parts.length != 4
          || !VERSION.equals(parts[0])
          || !parts[1].matches("-?[0-9]{1,18}")
          || !Sha256.isValid(parts[2])
          || !fingerprint.equals(parts[3])) {
        throw new InvalidSearchCursorException();
      }
      long micros = Long.parseLong(parts[1]);
      Instant at =
          Instant.ofEpochSecond(
              Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
      return new SearchCursor(at, new Sha256(parts[2]));
    } catch (IllegalArgumentException | DateTimeException e) {
      throw new InvalidSearchCursorException();
    }
  }
}
