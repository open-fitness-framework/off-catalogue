package org.openfitnessframework.off.catalogue.server.pages;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.PublicUrls;

/** Formatting for the templates: times, sizes and query values. */
public final class Fmt {

  private Fmt() {}

  /**
   * A time as RFC 3339 in UTC, as the API writes it.
   *
   * @param instant the time, or null
   * @return the text, or null
   */
  public static @Nullable String time(@Nullable Instant instant) {
    return instant == null ? null : DateTimeFormatter.ISO_INSTANT.format(instant);
  }

  /**
   * A byte count for people, with the exact number.
   *
   * @param size the number of bytes
   * @return e.g. {@code 1,234 bytes (1.2 KiB)}
   */
  public static String size(long size) {
    String exact = String.format(Locale.ROOT, "%,d bytes", size);
    if (size < 1024) {
      return exact;
    }
    String[] units = {"KiB", "MiB", "GiB", "TiB"};
    double value = size;
    int unit = -1;
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return exact + String.format(Locale.ROOT, " (%.1f %s)", value, units[unit]);
  }

  /**
   * Percent-encodes a query value (RFC 3986 unreserved characters stay).
   *
   * @param value the value
   * @return the encoded value
   */
  public static String q(String value) {
    return PublicUrls.encode(value);
  }
}
