package org.openfitnessframework.off.catalogue.store;

/**
 * The rule for artifact ids: an absolute URI (RFC 3986: a scheme, a colon and at least one more
 * character, only characters allowed in a URI, percent signs followed by two hexadecimal digits) of
 * at most 2048 characters. Ids are compared as exact strings, without normalisation.
 */
public final class ArtifactIds {

  /** The longest id accepted. */
  public static final int MAX_LENGTH = 2048;

  private static final String UNRESERVED_AND_RESERVED =
      "-._~:/?#[]@!$&'()*+,;="
          + "abcdefghijklmnopqrstuvwxyz"
          + "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
          + "0123456789";

  private ArtifactIds() {}

  /**
   * Checks an id.
   *
   * @param id the candidate
   * @return true if it is an absolute URI of at most 2048 characters
   */
  public static boolean isValid(String id) {
    if (id.isEmpty() || id.length() > MAX_LENGTH) {
      return false;
    }
    int colon = id.indexOf(':');
    if (colon < 1 || colon == id.length() - 1 || !isScheme(id.substring(0, colon))) {
      return false;
    }
    for (int i = colon + 1; i < id.length(); i++) {
      char c = id.charAt(i);
      if (c == '%') {
        if (i + 2 >= id.length() || !isHex(id.charAt(i + 1)) || !isHex(id.charAt(i + 2))) {
          return false;
        }
        i += 2;
      } else if (UNRESERVED_AND_RESERVED.indexOf(c) < 0) {
        return false;
      }
    }
    return true;
  }

  private static boolean isScheme(String scheme) {
    if (!isAlpha(scheme.charAt(0))) {
      return false;
    }
    for (int i = 1; i < scheme.length(); i++) {
      char c = scheme.charAt(i);
      if (!(isAlpha(c) || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.')) {
        return false;
      }
    }
    return true;
  }

  private static boolean isAlpha(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
  }

  private static boolean isHex(char c) {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
  }
}
