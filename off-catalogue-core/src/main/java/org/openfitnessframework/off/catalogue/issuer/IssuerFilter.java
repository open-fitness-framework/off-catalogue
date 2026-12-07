package org.openfitnessframework.off.catalogue.issuer;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.value.Uris;

/**
 * Which issuers a directory page holds: all, exactly one issuer, or every issuer whose URI starts
 * with a prefix.
 *
 * @param kind the kind of filter
 * @param value the issuer URI or the prefix; null for {@link Kind#ALL}
 */
public record IssuerFilter(Kind kind, @Nullable String value) {

  /** The longest issuer or prefix accepted, in characters. */
  public static final int MAX_LENGTH = 2048;

  /** The kinds of filter. */
  public enum Kind {
    /** Every issuer. */
    ALL,
    /** Exactly one issuer. */
    ISSUER,
    /** Every issuer whose URI starts with the value. */
    PREFIX
  }

  /** Checks the value against the kind. */
  public IssuerFilter {
    Objects.requireNonNull(kind, "kind");
    if ((kind == Kind.ALL) != (value == null)) {
      throw new IllegalArgumentException("A value is needed for ISSUER and PREFIX only.");
    }
    if (kind == Kind.ISSUER && !isValidIssuer(Objects.requireNonNull(value))) {
      throw new IllegalArgumentException("Not a valid issuer.");
    }
    if (kind == Kind.PREFIX && !isValidPrefix(Objects.requireNonNull(value))) {
      throw new IllegalArgumentException("Not a valid prefix.");
    }
  }

  /**
   * Every issuer.
   *
   * @return the filter
   */
  public static IssuerFilter all() {
    return new IssuerFilter(Kind.ALL, null);
  }

  /**
   * Exactly one issuer.
   *
   * @param issuer the issuer URI, see {@link #isValidIssuer}
   * @return the filter
   */
  public static IssuerFilter issuer(String issuer) {
    return new IssuerFilter(Kind.ISSUER, issuer);
  }

  /**
   * Every issuer whose URI starts with a prefix.
   *
   * @param prefix the prefix, see {@link #isValidPrefix}
   * @return the filter
   */
  public static IssuerFilter prefix(String prefix) {
    return new IssuerFilter(Kind.PREFIX, prefix);
  }

  /**
   * Whether a value can be an {@code issuer} filter: an absolute URI (off-core's rule, the one a
   * report's issuer passes) of at most {@link #MAX_LENGTH} characters.
   *
   * @param issuer the candidate
   * @return true if valid
   */
  public static boolean isValidIssuer(String issuer) {
    return isValidPrefix(issuer) && Uris.isAbsolute(issuer);
  }

  /**
   * Whether a value can be a {@code prefix} filter: not empty, at most {@link #MAX_LENGTH}
   * characters.
   *
   * @param prefix the candidate
   * @return true if valid
   */
  public static boolean isValidPrefix(String prefix) {
    return !prefix.isEmpty() && prefix.codePointCount(0, prefix.length()) <= MAX_LENGTH;
  }

  /**
   * The smallest string greater than every string that starts with the prefix (code point order,
   * which is UTF-8 byte order): the prefix without trailing {@code U+10FFFF} characters and its
   * last character raised by one.
   *
   * @param prefix the prefix
   * @return the exclusive upper bound, or null if there is none
   */
  public static @Nullable String upperBound(String prefix) {
    int[] codePoints = prefix.codePoints().toArray();
    int length = codePoints.length;
    while (length > 0 && codePoints[length - 1] == Character.MAX_CODE_POINT) {
      length--;
    }
    if (length == 0) {
      return null;
    }
    int next = codePoints[length - 1] + 1;
    if (next == Character.MIN_SURROGATE) {
      next = Character.MAX_SURROGATE + 1;
    }
    codePoints[length - 1] = next;
    return new String(codePoints, 0, length);
  }
}
