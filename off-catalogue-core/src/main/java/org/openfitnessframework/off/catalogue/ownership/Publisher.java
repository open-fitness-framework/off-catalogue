package org.openfitnessframework.off.catalogue.ownership;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The publisher behind a store, as checked by the gateway token: its {@code sub} (private, drives
 * ownership and provenance) and its optional public label.
 *
 * @param sub the gateway {@code sub}: 1 to 255 characters, compared byte for byte, never starting
 *     with {@code erased:}
 * @param label the public label of the gateway account (1 to 128 characters, no control
 *     characters), or null
 */
public record Publisher(String sub, @Nullable String label) {

  /** Prefix of pseudonyms; no token can carry a {@code sub} with it. */
  public static final String ERASED_PREFIX = "erased:";

  /** The longest {@code sub}, in characters. */
  public static final int MAX_SUB_LENGTH = 255;

  /** The longest label, in characters. */
  public static final int MAX_LABEL_LENGTH = 128;

  /**
   * Validates the publisher.
   *
   * @throws IllegalArgumentException if the sub or the label breaks the rules
   */
  public Publisher {
    Objects.requireNonNull(sub, "sub");
    if (!isValidSub(sub)) {
      throw new IllegalArgumentException("Invalid publisher sub.");
    }
    if (label != null && !isValidLabel(label)) {
      throw new IllegalArgumentException("Invalid publisher label.");
    }
  }

  /**
   * Checks a {@code sub}: 1 to 255 characters (code points), well-formed Unicode without NUL, not
   * starting with {@code erased:}.
   *
   * @param sub the candidate
   * @return true if a publisher may carry it
   */
  public static boolean isValidSub(String sub) {
    return isStorable(sub, MAX_SUB_LENGTH) && !sub.startsWith(ERASED_PREFIX);
  }

  /**
   * Checks a label: 1 to 128 characters (code points), well-formed Unicode, no control characters.
   *
   * @param label the candidate
   * @return true if it can be a publisher label
   */
  public static boolean isValidLabel(String label) {
    if (!isStorable(label, MAX_LABEL_LENGTH)) {
      return false;
    }
    return label.codePoints().noneMatch(Character::isISOControl);
  }

  private static boolean isStorable(String value, int maxCodePoints) {
    if (value.isEmpty() || value.indexOf('\0') >= 0) {
      return false;
    }
    int count = 0;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
          return false;
        }
        i++;
      } else if (Character.isLowSurrogate(c)) {
        return false;
      }
      count++;
    }
    return count <= maxCodePoints;
  }

  /**
   * A value for a {@code key="value"} log field: quoted, with quotes, backslashes and control
   * characters escaped.
   *
   * @param value e.g. a {@code sub}
   * @return the quoted value
   */
  public static String quote(String value) {
    StringBuilder out = new StringBuilder(value.length() + 2).append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '"' || c == '\\') {
        out.append('\\').append(c);
      } else if (Character.isISOControl(c)) {
        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
      } else {
        out.append(c);
      }
    }
    return out.append('"').toString();
  }

  /** The label only; the sub is personal data. */
  @Override
  public String toString() {
    return "Publisher[label=" + label + "]";
  }
}
