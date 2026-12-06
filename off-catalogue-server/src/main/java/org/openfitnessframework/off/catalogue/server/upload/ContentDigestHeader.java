package org.openfitnessframework.off.catalogue.server.upload;

import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The {@code Content-Digest} request header (RFC 9530): a structured-field dictionary (RFC 8941)
 * whose {@code sha-256} member, if present, is the expected SHA-256 of the body as a byte sequence.
 * Members of other algorithms are ignored.
 */
public final class ContentDigestHeader {

  /** The dictionary key of SHA-256. */
  public static final String SHA_256 = "sha-256";

  private static final int SHA_256_LENGTH = 32;

  private ContentDigestHeader() {}

  /**
   * Parses the header lines of a request.
   *
   * @param lines every {@code Content-Digest} line, in order (empty if the header is absent)
   * @return the expected digest as 64 lowercase hex characters, or empty without a {@code sha-256}
   *     member
   * @throws IllegalArgumentException if the header is not a valid dictionary, or its {@code
   *     sha-256} member is not a byte sequence of 32 bytes
   */
  public static Optional<String> expectedSha256(List<String> lines) {
    if (lines.isEmpty()) {
      return Optional.empty();
    }
    Map<String, Object> dictionary = new Parser(String.join(",", lines)).dictionary();
    Object member = dictionary.get(SHA_256);
    if (member == null) {
      return Optional.empty();
    }
    if (!(member instanceof byte[] bytes) || bytes.length != SHA_256_LENGTH) {
      throw new IllegalArgumentException("sha-256 must be a byte sequence of 32 bytes");
    }
    return Optional.of(HexFormat.of().formatHex(bytes));
  }

  /**
   * A strict RFC 8941 parser for dictionaries. Members are kept as their bare item value (byte
   * arrays for byte sequences); inner lists become a {@link List} marker. Parameters are parsed and
   * dropped.
   */
  static final class Parser {

    private final String input;
    private int pos;

    Parser(String input) {
      this.input = input;
    }

    Map<String, Object> dictionary() {
      for (int i = 0; i < input.length(); i++) {
        char c = input.charAt(i);
        if ((c < 0x20 && c != '\t') || c > 0x7e) {
          throw fail();
        }
      }
      skipSpaces();
      Map<String, Object> members = new LinkedHashMap<>();
      if (atEnd()) {
        // An empty dictionary is a parse failure for a header that is present
        throw fail();
      }
      while (true) {
        String key = key();
        Object value;
        if (peek() == '=') {
          pos++;
          value = itemOrInnerList();
        } else {
          parameters();
          value = true;
        }
        members.put(key, value);
        skipOws();
        if (atEnd()) {
          return members;
        }
        if (peek() != ',') {
          throw fail();
        }
        pos++;
        skipOws();
        if (atEnd()) {
          throw fail();
        }
      }
    }

    private Object itemOrInnerList() {
      if (peek() == '(') {
        pos++;
        while (true) {
          skipSpaces();
          if (peek() == ')') {
            pos++;
            parameters();
            return List.of();
          }
          bareItem();
          parameters();
          char next = peek();
          if (next != ' ' && next != ')') {
            throw fail();
          }
        }
      }
      Object value = bareItem();
      parameters();
      return value;
    }

    private void parameters() {
      while (peek() == ';') {
        pos++;
        skipSpaces();
        key();
        if (peek() == '=') {
          pos++;
          bareItem();
        }
      }
    }

    private String key() {
      char first = peek();
      if (!(isLower(first) || first == '*')) {
        throw fail();
      }
      int start = pos;
      while (!atEnd()) {
        char c = input.charAt(pos);
        if (isLower(c) || isDigit(c) || c == '_' || c == '-' || c == '.' || c == '*') {
          pos++;
        } else {
          break;
        }
      }
      return input.substring(start, pos);
    }

    private Object bareItem() {
      char c = peek();
      if (c == '-' || isDigit(c)) {
        return number();
      }
      if (c == '"') {
        return string();
      }
      if (c == '*' || isAlpha(c)) {
        return token();
      }
      if (c == ':') {
        return byteSequence();
      }
      if (c == '?') {
        return bool();
      }
      throw fail();
    }

    private Object number() {
      int start = pos;
      if (peek() == '-') {
        pos++;
      }
      int digitsStart = pos;
      int dot = -1;
      while (!atEnd()) {
        char c = input.charAt(pos);
        if (isDigit(c)) {
          pos++;
        } else if (c == '.' && dot < 0) {
          dot = pos;
          pos++;
        } else {
          break;
        }
      }
      int length = pos - digitsStart;
      if (length == 0 || dot == digitsStart) {
        throw fail();
      }
      if (dot < 0) {
        if (length > 15) {
          throw fail();
        }
        return Long.parseLong(input.substring(start, pos));
      }
      int integerDigits = dot - digitsStart;
      int fractionDigits = pos - dot - 1;
      if (integerDigits > 12 || fractionDigits < 1 || fractionDigits > 3) {
        throw fail();
      }
      return Double.parseDouble(input.substring(start, pos));
    }

    private String string() {
      pos++;
      StringBuilder out = new StringBuilder();
      while (!atEnd()) {
        char c = input.charAt(pos++);
        if (c == '\\') {
          char escaped = peek();
          if (escaped != '"' && escaped != '\\') {
            throw fail();
          }
          out.append(escaped);
          pos++;
        } else if (c == '"') {
          return out.toString();
        } else if (c < 0x20 || c > 0x7e) {
          throw fail();
        } else {
          out.append(c);
        }
      }
      throw fail();
    }

    private String token() {
      int start = pos;
      pos++;
      while (!atEnd() && isTokenChar(input.charAt(pos))) {
        pos++;
      }
      return input.substring(start, pos);
    }

    private byte[] byteSequence() {
      pos++;
      int end = input.indexOf(':', pos);
      if (end < 0) {
        throw fail();
      }
      String encoded = input.substring(pos, end);
      for (int i = 0; i < encoded.length(); i++) {
        char c = encoded.charAt(i);
        if (!(isAlpha(c) || isDigit(c) || c == '+' || c == '/' || c == '=')) {
          throw fail();
        }
      }
      pos = end + 1;
      try {
        return Base64.getDecoder().decode(encoded);
      } catch (IllegalArgumentException e) {
        throw fail();
      }
    }

    private Boolean bool() {
      pos++;
      char c = peek();
      if (c == '1' || c == '0') {
        pos++;
        return c == '1';
      }
      throw fail();
    }

    private static boolean isLower(char c) {
      return c >= 'a' && c <= 'z';
    }

    private static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }

    private static boolean isAlpha(char c) {
      return isLower(c) || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTokenChar(char c) {
      return isAlpha(c) || isDigit(c) || "!#$%&'*+-.^_`|~:/".indexOf(c) >= 0;
    }

    private void skipSpaces() {
      while (!atEnd() && input.charAt(pos) == ' ') {
        pos++;
      }
    }

    private void skipOws() {
      while (!atEnd() && (input.charAt(pos) == ' ' || input.charAt(pos) == '\t')) {
        pos++;
      }
    }

    private boolean atEnd() {
      return pos >= input.length();
    }

    /** The next character, or NUL at the end (NUL is never valid in a header). */
    private char peek() {
      return atEnd() ? '\0' : input.charAt(pos);
    }

    private static IllegalArgumentException fail() {
      return new IllegalArgumentException("not a valid structured-field dictionary");
    }
  }

  /**
   * Test hook: parses a dictionary.
   *
   * @param header the header value
   * @return the members
   */
  static Map<String, Object> parse(@Nullable String header) {
    return new Parser(header == null ? "" : header).dictionary();
  }
}
