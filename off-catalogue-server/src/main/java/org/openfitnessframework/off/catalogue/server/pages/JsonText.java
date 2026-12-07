package org.openfitnessframework.off.catalogue.server.pages;

/**
 * Indents JSON text for reading, token by token: strings, numbers and escapes stay exactly as
 * written, only whitespace between tokens changes. The input is JSON the catalogue checked when it
 * was stored.
 */
final class JsonText {

  private static final String INDENT = "  ";

  private JsonText() {}

  /**
   * Indents JSON text with two spaces per level.
   *
   * @param json the JSON text
   * @return the indented text
   */
  static String indent(String json) {
    StringBuilder out = new StringBuilder(json.length() + json.length() / 4);
    int depth = 0;
    boolean inString = false;
    boolean escaped = false;
    for (int i = 0; i < json.length(); i++) {
      char c = json.charAt(i);
      if (inString) {
        out.append(c);
        if (escaped) {
          escaped = false;
        } else if (c == '\\') {
          escaped = true;
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      switch (c) {
        case '"' -> {
          inString = true;
          out.append(c);
        }
        case '{', '[' -> {
          char close = c == '{' ? '}' : ']';
          int next = nextToken(json, i + 1);
          if (next < json.length() && json.charAt(next) == close) {
            out.append(c).append(close);
            i = next;
          } else {
            depth++;
            out.append(c);
            newline(out, depth);
          }
        }
        case '}', ']' -> {
          depth = Math.max(0, depth - 1);
          newline(out, depth);
          out.append(c);
        }
        case ',' -> {
          out.append(c);
          newline(out, depth);
        }
        case ':' -> out.append(": ");
        case ' ', '\t', '\n', '\r' -> {
          // whitespace between tokens is replaced
        }
        default -> out.append(c);
      }
    }
    return out.toString();
  }

  private static int nextToken(String json, int from) {
    int i = from;
    while (i < json.length() && " \t\n\r".indexOf(json.charAt(i)) >= 0) {
      i++;
    }
    return i;
  }

  private static void newline(StringBuilder out, int depth) {
    out.append('\n');
    out.append(INDENT.repeat(depth));
  }
}
