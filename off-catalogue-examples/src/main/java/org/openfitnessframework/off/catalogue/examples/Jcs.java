package org.openfitnessframework.off.catalogue.examples;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The JSON Canonicalization Scheme (RFC 8785): members sorted by their UTF-16 code units, minimal
 * string escapes, numbers in the ECMAScript form of the IEEE 754 double they denote.
 */
public final class Jcs {

  private Jcs() {}

  /** The canonical UTF-8 bytes of a value read by {@link Json}. */
  public static byte[] canonical(Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out, true);
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  static void write(Object value, StringBuilder out, boolean sorted) {
    if (value instanceof Map<?, ?> map) {
      List<Map.Entry<?, ?>> members = new ArrayList<>(map.entrySet());
      if (sorted) {
        // String.compareTo compares UTF-16 code units, as RFC 8785 asks
        members.sort((a, b) -> ((String) a.getKey()).compareTo((String) b.getKey()));
      }
      out.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> member : members) {
        if (!first) {
          out.append(',');
        }
        first = false;
        string((String) member.getKey(), out);
        out.append(':');
        write(member.getValue(), out, sorted);
      }
      out.append('}');
    } else if (value instanceof List<?> list) {
      out.append('[');
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) {
          out.append(',');
        }
        write(list.get(i), out, sorted);
      }
      out.append(']');
    } else if (value instanceof String s) {
      string(s, out);
    } else if (value instanceof BigDecimal number) {
      out.append(number(number.doubleValue()));
    } else if (value instanceof Number number) {
      out.append(number(number.doubleValue()));
    } else if (value instanceof Boolean b) {
      out.append(b.booleanValue() ? "true" : "false");
    } else if (value.equals(Json.NULL)) {
      out.append("null");
    } else {
      throw new IllegalArgumentException("not a JSON value: " + value);
    }
  }

  private static void string(String s, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  /** The ECMAScript {@code Number.prototype.toString} form of a double (RFC 8785 §3.2.2.3). */
  static String number(double value) {
    if (Double.isNaN(value) || Double.isInfinite(value)) {
      throw new IllegalArgumentException("NaN and infinity are not JSON numbers");
    }
    if (value == 0) {
      return "0";
    }
    String sign = value < 0 ? "-" : "";
    // Since JDK 19, Double.toString gives the shortest digits that round-trip, as ECMAScript does
    BigDecimal exact = new BigDecimal(Double.toString(Math.abs(value))).stripTrailingZeros();
    String digits = exact.unscaledValue().toString();
    int k = digits.length();
    int n = k - exact.scale(); // value = 0.digits × 10^n
    StringBuilder out = new StringBuilder(sign);
    if (k <= n && n <= 21) {
      out.append(digits).append("0".repeat(n - k));
    } else if (0 < n && n <= 21) {
      out.append(digits, 0, n).append('.').append(digits, n, k);
    } else if (-6 < n && n <= 0) {
      out.append("0.").append("0".repeat(-n)).append(digits);
    } else {
      int exponent = n - 1;
      out.append(digits.charAt(0));
      if (k > 1) {
        out.append('.').append(digits, 1, k);
      }
      out.append('e').append(exponent < 0 ? "-" : "+").append(Math.abs(exponent));
    }
    return out.toString();
  }
}
