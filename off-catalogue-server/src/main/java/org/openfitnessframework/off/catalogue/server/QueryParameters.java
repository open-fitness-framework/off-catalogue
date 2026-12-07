package org.openfitnessframework.off.catalogue.server;

import java.io.ByteArrayOutputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Query parameters decoded as RFC 3986 percent-encoding (UTF-8): {@code +} stays a plus sign, so
 * that ids are compared exactly as their encoders meant them.
 */
public final class QueryParameters {

  private final Map<String, List<@Nullable String>> values;

  private QueryParameters(Map<String, List<@Nullable String>> values) {
    this.values = values;
  }

  /**
   * Parses a raw query string.
   *
   * @param rawQuery the query without {@code ?}, or null
   * @return the parameters; a value that cannot be decoded is kept as null
   */
  public static QueryParameters parse(@Nullable String rawQuery) {
    Map<String, List<@Nullable String>> values = new LinkedHashMap<>();
    if (rawQuery != null && !rawQuery.isEmpty()) {
      for (String pair : rawQuery.split("&", -1)) {
        if (pair.isEmpty()) {
          continue;
        }
        int eq = pair.indexOf('=');
        String name = decode(eq < 0 ? pair : pair.substring(0, eq));
        if (name == null) {
          continue;
        }
        String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
        values.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
      }
    }
    return new QueryParameters(values);
  }

  /**
   * All values of a parameter.
   *
   * @param name the name
   * @return the values in order (null for one that could not be decoded); empty if absent
   */
  public List<@Nullable String> all(String name) {
    return values.getOrDefault(name, List.of());
  }

  /**
   * The parameters without empty values, as a page form sends them for fields left blank (PROJ-15):
   * an empty field is no filter. Undecodable values stay, so that they are refused as in the API.
   *
   * @return the parameters without empty values
   */
  public QueryParameters withoutEmpty() {
    Map<String, List<@Nullable String>> kept = new LinkedHashMap<>();
    values.forEach((name, list) -> {
      List<@Nullable String> nonEmpty = new ArrayList<>();
      for (String value : list) {
        if (value == null || !value.isEmpty()) {
          nonEmpty.add(value);
        }
      }
      if (!nonEmpty.isEmpty()) {
        kept.put(name, nonEmpty);
      }
    });
    return new QueryParameters(kept);
  }

  /**
   * The first value of a parameter, for showing it again in a form.
   *
   * @param name the name
   * @return the first decodable value, or null
   */
  public @Nullable String first(String name) {
    for (String value : all(name)) {
      if (value != null) {
        return value;
      }
    }
    return null;
  }

  /** Decodes percent-encoding as UTF-8; null if malformed. */
  static @Nullable String decode(String raw) {
    if (raw.indexOf('%') < 0) {
      return raw;
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c == '%') {
        if (i + 2 >= raw.length()) {
          return null;
        }
        int hi = Character.digit(raw.charAt(i + 1), 16);
        int lo = Character.digit(raw.charAt(i + 2), 16);
        if (hi < 0 || lo < 0) {
          return null;
        }
        bytes.write(hi * 16 + lo);
        i += 2;
      } else if (c < 0x80) {
        bytes.write(c);
      } else {
        byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
        bytes.write(encoded, 0, encoded.length);
      }
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray()))
          .toString();
    } catch (CharacterCodingException e) {
      return null;
    }
  }
}
