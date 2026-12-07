package org.openfitnessframework.off.catalogue.search;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.issuer.IssuerFilter;

/**
 * The filters of the definitions list (PROJ-15 AC-1), combined with AND; none lists every
 * definition.
 *
 * @param kind {@code test} or {@code measurement}, or null
 * @param prefix the start of the definition {@code id}, or null
 * @param includeWithdrawn whether withdrawn definitions are listed too (PROJ-12)
 */
public record DefinitionFilter(
    @Nullable String kind, @Nullable String prefix, boolean includeWithdrawn) {

  /** The kinds of assertion definitions. */
  public static final List<String> KINDS = List.of("test", "measurement");

  /** The longest prefix accepted, in characters. */
  public static final int MAX_PREFIX_LENGTH = 2048;

  /** Checks the values. */
  public DefinitionFilter {
    if (kind != null && !isValidKind(kind)) {
      throw new IllegalArgumentException("kind must be test or measurement.");
    }
    if (prefix != null && !isValidPrefix(prefix)) {
      throw new IllegalArgumentException("Not a valid prefix.");
    }
  }

  /**
   * Whether a value can be a {@code kind} filter.
   *
   * @param kind the candidate
   * @return true for {@code test} and {@code measurement}
   */
  public static boolean isValidKind(String kind) {
    return KINDS.contains(kind);
  }

  /**
   * Whether a value can be a {@code prefix} filter: 1 to {@link #MAX_PREFIX_LENGTH} characters,
   * without NUL.
   *
   * @param prefix the candidate
   * @return true if valid
   */
  public static boolean isValidPrefix(String prefix) {
    return IssuerFilter.isValidPrefix(prefix) && prefix.indexOf('\0') < 0;
  }

  /** The exclusive upper bound of the prefix range, or null if there is none. */
  @Nullable String upperBound() {
    return prefix == null ? null : IssuerFilter.upperBound(prefix);
  }

  /** A fingerprint of every filter, for the cursor. */
  String fingerprint() {
    List<String> parts = new ArrayList<>();
    parts.add("definitions");
    if (kind != null) {
      parts.add("kind");
      parts.add(kind);
    }
    if (prefix != null) {
      parts.add("prefix");
      parts.add(prefix);
    }
    if (includeWithdrawn) {
      parts.add("withdrawn");
      parts.add("include");
    }
    return ReportFilter.fingerprint(parts);
  }
}
