package org.openfitnessframework.off.catalogue;

import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.slf4j.event.KeyValuePair;

/** Renders a log event for assertions: the event name and its fields as {@code key=value}. */
public final class LogEvents {

  private LogEvents() {}

  /**
   * The event as {@code <event> key=value key=value}, the fields in the order they were added.
   *
   * @param event the logged event
   * @return the text
   */
  public static String text(ILoggingEvent event) {
    StringBuilder out = new StringBuilder(String.valueOf(event.getMessage()));
    List<KeyValuePair> pairs = event.getKeyValuePairs();
    if (pairs != null) {
      for (KeyValuePair pair : pairs) {
        out.append(' ').append(pair.key).append('=').append(value(pair.value));
      }
    }
    return out.toString();
  }

  private static String value(Object value) {
    if (value instanceof Iterable<?> items) {
      StringBuilder out = new StringBuilder();
      for (Object item : items) {
        if (!out.isEmpty()) {
          out.append(',');
        }
        out.append(item);
      }
      return out.toString();
    }
    return String.valueOf(value);
  }
}
