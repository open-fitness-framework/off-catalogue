package org.openfitnessframework.off.catalogue.server.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.encoder.EncoderBase;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.event.KeyValuePair;

/**
 * Writes every log event as one JSON object on one line (PROJ-13 AC-1, AC-4, AC-5):
 *
 * <ul>
 *   <li>{@code ts} (RFC 3339, UTC, milliseconds), {@code level}, {@code event};
 *   <li>{@code requestId} and {@code publisher} from the request context, when set;
 *   <li>the event's key-value pairs as top-level members with their JSON types;
 *   <li>{@code error} (exception class) and {@code stackTrace} for an event logged with an
 *       exception, which only the handler of unexpected errors does;
 *   <li>for loggers outside the OFC: {@code event} {@code library.log}, {@code logger} and {@code
 *       message}.
 * </ul>
 *
 * Every string is escaped here, so any {@code sub} gives valid JSON (EC-5).
 */
public final class JsonLineEncoder extends EncoderBase<ILoggingEvent> {

  /** Loggers of the OFC; every other logger is a library. */
  public static final String OFC_LOGGERS = "org.openfitnessframework.off.catalogue";

  /** Event of a library line. */
  public static final String LIBRARY_EVENT = "library.log";

  private static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
          .withZone(ZoneOffset.UTC);

  private static final byte[] NO_BYTES = new byte[0];

  @Override
  public byte[] headerBytes() {
    return NO_BYTES;
  }

  @Override
  public byte[] footerBytes() {
    return NO_BYTES;
  }

  @Override
  public byte[] encode(ILoggingEvent event) {
    return line(event).getBytes(StandardCharsets.UTF_8);
  }

  /**
   * The JSON line of an event, with the trailing line break.
   *
   * @param event the event
   * @return one line
   */
  public static String line(ILoggingEvent event) {
    StringBuilder out = new StringBuilder(256).append('{');
    member(out, "ts", TS.format(Instant.ofEpochMilli(event.getTimeStamp())));
    member(out, "level", event.getLevel().toString());
    boolean ours = isOfc(event.getLoggerName());
    member(out, "event", ours ? String.valueOf(event.getMessage()) : LIBRARY_EVENT);
    Map<String, String> mdc = event.getMDCPropertyMap();
    String requestId = mdc.get(RequestContext.REQUEST_ID);
    if (requestId != null) {
      member(out, RequestContext.REQUEST_ID, requestId);
    }
    String publisher = mdc.get(RequestContext.PUBLISHER);
    if (publisher != null) {
      member(out, RequestContext.PUBLISHER, publisher);
    }
    if (ours) {
      List<KeyValuePair> pairs = event.getKeyValuePairs();
      if (pairs != null) {
        for (KeyValuePair pair : pairs) {
          if (out.length() > 1) {
            out.append(',');
          }
          string(out, pair.key);
          out.append(':');
          value(out, pair.value);
        }
      }
    } else {
      member(out, "logger", event.getLoggerName());
      member(out, "message", String.valueOf(event.getFormattedMessage()));
    }
    IThrowableProxy thrown = event.getThrowableProxy();
    if (thrown != null) {
      member(out, "error", thrown.getClassName());
      if (ours) {
        member(out, "stackTrace", stackTrace(thrown));
      }
    }
    return out.append('}').append(CoreConstants.LINE_SEPARATOR).toString();
  }

  static boolean isOfc(@Nullable String loggerName) {
    return loggerName != null
        && (loggerName.equals(OFC_LOGGERS) || loggerName.startsWith(OFC_LOGGERS + "."));
  }

  private static void member(StringBuilder out, String name, String value) {
    if (out.length() > 1) {
      out.append(',');
    }
    string(out, name);
    out.append(':');
    string(out, value);
  }

  private static void value(StringBuilder out, @Nullable Object value) {
    switch (value) {
      case null -> out.append("null");
      case Boolean b -> out.append(b.booleanValue());
      case Double d -> finite(out, d, Double.isFinite(d));
      case Float f -> finite(out, f, Float.isFinite(f));
      // Integer, Long, Short, Byte, BigInteger, BigDecimal: always valid JSON numbers
      case Number n -> out.append(n);
      case Iterable<?> items -> {
        out.append('[');
        boolean first = true;
        for (Object item : items) {
          if (!first) {
            out.append(',');
          }
          first = false;
          value(out, item);
        }
        out.append(']');
      }
      default -> string(out, value.toString());
    }
  }

  /** NaN and infinities are not JSON numbers: written as strings. */
  private static void finite(StringBuilder out, Number n, boolean finite) {
    if (finite) {
      out.append(n);
    } else {
      string(out, n.toString());
    }
  }

  /** The trace with causes and suppressed exceptions, as the JDK prints it. */
  private static String stackTrace(IThrowableProxy thrown) {
    StringBuilder trace = new StringBuilder();
    appendTrace(trace, thrown, "", 0);
    return trace.toString();
  }

  private static void appendTrace(
      StringBuilder trace, IThrowableProxy thrown, String caption, int depth) {
    if (depth > 20) {
      return;
    }
    trace.append(caption).append(thrown.getClassName());
    if (thrown.getMessage() != null) {
      trace.append(": ").append(thrown.getMessage());
    }
    trace.append('\n');
    StackTraceElementProxy[] frames = thrown.getStackTraceElementProxyArray();
    int common = thrown.getCommonFrames();
    for (int i = 0; i < frames.length - common; i++) {
      trace.append("\tat ").append(frames[i].getStackTraceElement()).append('\n');
    }
    if (common > 0) {
      trace.append("\t... ").append(common).append(" more\n");
    }
    for (IThrowableProxy suppressed : thrown.getSuppressed()) {
      appendTrace(trace, suppressed, "Suppressed: ", depth + 1);
    }
    IThrowableProxy cause = thrown.getCause();
    if (cause != null) {
      appendTrace(trace, cause, "Caused by: ", depth + 1);
    }
  }

  /** A JSON string (RFC 8259), with every control character escaped. */
  private static void string(StringBuilder out, String value) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20
              || c == 0x2028
              || c == 0x2029
              || (Character.isSurrogate(c) && !paired(value, i))) {
            out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  /** Whether the surrogate at {@code i} is part of a valid pair (else it is escaped). */
  private static boolean paired(String value, int i) {
    char c = value.charAt(i);
    if (Character.isHighSurrogate(c)) {
      return i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1));
    }
    return i > 0 && Character.isHighSurrogate(value.charAt(i - 1));
  }
}
