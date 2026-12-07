package org.openfitnessframework.off.catalogue.examples;

import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A small strict JSON reader (RFC 8259) for the vendored examples and the OFC's answers, with the
 * JDK only. Values are {@link Map} (insertion order), {@link List}, {@link String}, {@link
 * BigDecimal}, {@link Boolean} and {@link #NULL}. Duplicate member names, a byte order mark,
 * trailing content and invalid UTF-8 are refused.
 */
public final class Json {

  /** The JSON {@code null}. */
  public static final Object NULL =
      new Object() {
        @Override
        public String toString() {
          return "null";
        }
      };

  private static final int MAX_DEPTH = 64;

  private final String text;
  private int pos;

  private Json(String text) {
    this.text = text;
  }

  /** Reads one JSON document from UTF-8 bytes. */
  public static Object parse(byte[] utf8) {
    String text;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(java.nio.ByteBuffer.wrap(utf8))
              .toString();
    } catch (CharacterCodingException e) {
      throw new JsonException("not UTF-8");
    }
    return parse(text);
  }

  /** Reads one JSON document. */
  public static Object parse(String text) {
    if (text.startsWith("﻿")) {
      throw new JsonException("byte order mark");
    }
    Json reader = new Json(text);
    reader.whitespace();
    Object value = reader.value(0);
    reader.whitespace();
    if (reader.pos != text.length()) {
      throw reader.error("trailing content");
    }
    return value;
  }

  /** The value as a JSON object. */
  @SuppressWarnings("unchecked")
  public static Map<String, Object> object(Object value, String what) {
    if (value instanceof Map<?, ?> map) {
      return (Map<String, Object>) map;
    }
    throw new JsonException(what + " is not a JSON object");
  }

  /** The value as a JSON array. */
  @SuppressWarnings("unchecked")
  public static List<Object> array(Object value, String what) {
    if (value instanceof List<?> list) {
      return (List<Object>) list;
    }
    throw new JsonException(what + " is not a JSON array");
  }

  /** A member of an object, if present. */
  public static Optional<Object> member(Map<String, Object> object, String name) {
    return object.containsKey(name)
        ? Optional.ofNullable(object.getOrDefault(name, NULL))
        : Optional.empty();
  }

  /** A string member of an object. */
  public static String string(Map<String, Object> object, String name) {
    Object value = object.getOrDefault(name, NULL);
    if (value instanceof String s) {
      return s;
    }
    throw new JsonException("member " + name + " is missing or not a string");
  }

  /** An object member of an object. */
  public static Map<String, Object> object(Map<String, Object> object, String name) {
    return object(object.getOrDefault(name, NULL), "member " + name);
  }

  /** An array member of an object. */
  public static List<Object> array(Map<String, Object> object, String name) {
    return array(object.getOrDefault(name, NULL), "member " + name);
  }

  /** The compact JSON text of a value, members in insertion order (not canonical). */
  public static String write(Object value) {
    StringBuilder out = new StringBuilder();
    Jcs.write(value, out, false);
    return out.toString();
  }

  private Object value(int depth) {
    if (depth > MAX_DEPTH) {
      throw error("nested too deeply");
    }
    if (pos >= text.length()) {
      throw error("unexpected end");
    }
    char c = text.charAt(pos);
    return switch (c) {
      case '{' -> object(depth);
      case '[' -> array(depth);
      case '"' -> string();
      case 't' -> literal("true", true);
      case 'f' -> literal("false", false);
      case 'n' -> literal("null", NULL);
      default -> number();
    };
  }

  private Map<String, Object> object(int depth) {
    pos++;
    Map<String, Object> members = new LinkedHashMap<>();
    whitespace();
    if (peek('}')) {
      pos++;
      return Collections.unmodifiableMap(members);
    }
    while (true) {
      whitespace();
      if (!peek('"')) {
        throw error("member name expected");
      }
      String name = string();
      if (members.containsKey(name)) {
        throw error("duplicate member name " + name);
      }
      whitespace();
      expect(':');
      whitespace();
      members.put(name, value(depth + 1));
      whitespace();
      if (peek(',')) {
        pos++;
        continue;
      }
      expect('}');
      return Collections.unmodifiableMap(members);
    }
  }

  private List<Object> array(int depth) {
    pos++;
    List<Object> items = new ArrayList<>();
    whitespace();
    if (peek(']')) {
      pos++;
      return Collections.unmodifiableList(items);
    }
    while (true) {
      whitespace();
      items.add(value(depth + 1));
      whitespace();
      if (peek(',')) {
        pos++;
        continue;
      }
      expect(']');
      return Collections.unmodifiableList(items);
    }
  }

  private String string() {
    pos++;
    StringBuilder out = new StringBuilder();
    while (true) {
      if (pos >= text.length()) {
        throw error("unterminated string");
      }
      char c = text.charAt(pos++);
      if (c == '"') {
        return out.toString();
      }
      if (c < 0x20) {
        throw error("control character in string");
      }
      if (c != '\\') {
        out.append(c);
        continue;
      }
      if (pos >= text.length()) {
        throw error("unterminated escape");
      }
      char e = text.charAt(pos++);
      switch (e) {
        case '"', '\\', '/' -> out.append(e);
        case 'b' -> out.append('\b');
        case 'f' -> out.append('\f');
        case 'n' -> out.append('\n');
        case 'r' -> out.append('\r');
        case 't' -> out.append('\t');
        case 'u' -> {
          if (pos + 4 > text.length()) {
            throw error("short unicode escape");
          }
          try {
            out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
          } catch (NumberFormatException ex) {
            throw error("invalid unicode escape");
          }
          pos += 4;
        }
        default -> throw error("invalid escape");
      }
    }
  }

  private Object literal(String word, Object value) {
    if (!text.startsWith(word, pos)) {
      throw error("invalid literal");
    }
    pos += word.length();
    return value;
  }

  private BigDecimal number() {
    int start = pos;
    if (peek('-')) {
      pos++;
    }
    if (peek('0')) {
      pos++;
    } else if (digit()) {
      while (digit()) {
        pos++;
      }
    } else {
      throw error("unexpected character");
    }
    if (peek('.')) {
      pos++;
      if (!digit()) {
        throw error("digit expected");
      }
      while (digit()) {
        pos++;
      }
    }
    if (peek('e') || peek('E')) {
      pos++;
      if (peek('+') || peek('-')) {
        pos++;
      }
      if (!digit()) {
        throw error("digit expected");
      }
      while (digit()) {
        pos++;
      }
    }
    return new BigDecimal(text.substring(start, pos));
  }

  private boolean digit() {
    return pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9';
  }

  private boolean peek(char c) {
    return pos < text.length() && text.charAt(pos) == c;
  }

  private void expect(char c) {
    if (!peek(c)) {
      throw error("'" + c + "' expected");
    }
    pos++;
  }

  private void whitespace() {
    while (pos < text.length()) {
      char c = text.charAt(pos);
      if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
        return;
      }
      pos++;
    }
  }

  private JsonException error(String message) {
    return new JsonException(message + " at offset " + pos);
  }

  /** A document that is not strict JSON, or not of the expected shape. */
  public static final class JsonException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public JsonException(String message) {
      super(message);
    }
  }
}
