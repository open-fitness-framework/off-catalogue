package org.openfitnessframework.off.catalogue.store;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

/**
 * The opaque cursor of the versions list: the last ref's time and digest and a fingerprint of the
 * id, base64url-encoded. Callers treat it as opaque.
 *
 * @param storedAt time of the last ref of the previous page
 * @param digest digest of the last ref of the previous page
 */
record VersionsCursor(Instant storedAt, Sha256 digest) {

  private static final String VERSION = "v1";
  private static final int FINGERPRINT_BYTES = 8;

  /** Encodes the cursor for the given id. */
  String encode(String id) {
    long micros = storedAt.getEpochSecond() * 1_000_000L + storedAt.getNano() / 1_000;
    String plain = VERSION + "." + micros + "." + digest.hex() + "." + fingerprint(id);
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
  }

  /**
   * Decodes a cursor.
   *
   * @throws InvalidCursorException if it is malformed or was made for another id
   */
  static VersionsCursor decode(String cursor, String id) {
    try {
      String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
      String[] parts = plain.split("\\.", -1);
      if (parts.length != 4
          || !VERSION.equals(parts[0])
          || !Sha256.isValid(parts[2])
          || !fingerprint(id).equals(parts[3])
          || !parts[1].matches("-?[0-9]{1,19}")) {
        throw new InvalidCursorException();
      }
      long micros = Long.parseLong(parts[1]);
      Instant at =
          Instant.ofEpochSecond(
              Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
      return new VersionsCursor(at, new Sha256(parts[2]));
    } catch (IllegalArgumentException | java.time.DateTimeException e) {
      throw new InvalidCursorException();
    }
  }

  private static String fingerprint(String id) {
    byte[] hash = Sha256.newMessageDigest().digest(id.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(hash, 0, FINGERPRINT_BYTES);
  }
}
