package org.openfitnessframework.off.catalogue.store;

import java.util.regex.Pattern;

/**
 * The syntax check for media types (RFC 9110 {@code type/subtype} with optional parameters). The
 * value is later sent as {@code Content-Type}, so control characters are never accepted.
 */
public final class MediaTypes {

  /** The longest media type accepted. */
  public static final int MAX_LENGTH = 255;

  private static final String TOKEN = "[!#$%&'*+.^_`|~0-9A-Za-z-]+";
  private static final String QUOTED =
      "\"(?:[\\t \\x21\\x23-\\x5B\\x5D-\\x7E]|\\\\[\\t \\x21-\\x7E])*\"";
  private static final Pattern MEDIA_TYPE =
      Pattern.compile(
          TOKEN
              + "/"
              + TOKEN
              + "(?:[ \\t]*;[ \\t]*"
              + TOKEN
              + "=(?:"
              + TOKEN
              + "|"
              + QUOTED
              + "))*");

  private MediaTypes() {}

  /**
   * Checks a media type.
   *
   * @param mediaType the candidate, e.g. {@code application/json} or {@code text/plain;
   *     charset=utf-8}
   * @return true if it is syntactically a media type of at most 255 characters
   */
  public static boolean isValid(String mediaType) {
    return mediaType.length() <= MAX_LENGTH && MEDIA_TYPE.matcher(mediaType).matches();
  }
}
