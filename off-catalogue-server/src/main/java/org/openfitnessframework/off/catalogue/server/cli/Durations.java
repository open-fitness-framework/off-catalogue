package org.openfitnessframework.off.catalogue.server.cli;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses durations of the options: {@code 30s}, {@code 5m}, {@code 1h}, {@code 500ms} or ISO-8601.
 */
final class Durations {

  private static final Pattern SIMPLE = Pattern.compile("([0-9]{1,9})(ms|s|m|h)?");

  private Durations() {}

  /**
   * Parses a positive duration.
   *
   * @param value e.g. {@code 1h} or {@code PT1H}; a plain number means seconds
   * @return the duration
   * @throws IllegalArgumentException if the value is not a positive duration
   */
  static Duration parse(String value) {
    String trimmed = value.trim();
    Matcher m = SIMPLE.matcher(trimmed.toLowerCase(Locale.ROOT));
    Duration duration;
    if (m.matches()) {
      long amount = Long.parseLong(m.group(1));
      String unit = m.group(2) == null ? "s" : m.group(2);
      duration =
          switch (unit) {
            case "ms" -> Duration.ofMillis(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> Duration.ofSeconds(amount);
          };
    } else {
      try {
        duration = Duration.parse(trimmed);
      } catch (DateTimeParseException e) {
        throw new IllegalArgumentException("not a duration: use e.g. 30s, 5m, 1h or PT1H");
      }
    }
    if (duration.isNegative() || duration.isZero()) {
      throw new IllegalArgumentException("the duration must be positive");
    }
    return duration;
  }
}
