package org.openfitnessframework.off.catalogue.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Captures every log line as the JSON line {@code ofc serve} writes, encoded at once on the logging
 * thread (so that the request context is the one of the request). Sets the OFC's level for the
 * test; closing restores the defaults.
 */
public final class CapturedLines extends AppenderBase<ILoggingEvent> implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final List<String> lines = new ArrayList<>();

  private CapturedLines() {}

  /**
   * Starts capturing on the root logger.
   *
   * @param level the level of the OFC's loggers during the test
   * @return the capture
   */
  public static CapturedLines start(Level level) {
    CapturedLines captured = new CapturedLines();
    captured.setContext((ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory());
    captured.start();
    LogSettings.apply(level);
    root().addAppender(captured);
    return captured;
  }

  private static Logger root() {
    return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
  }

  @Override
  protected synchronized void append(ILoggingEvent event) {
    lines.add(JsonLineEncoder.line(event));
  }

  /**
   * The lines so far.
   *
   * @return a copy, each with its line break
   */
  public synchronized List<String> lines() {
    return List.copyOf(lines);
  }

  /**
   * The lines so far, parsed.
   *
   * @return one JSON object per line
   */
  public List<JsonNode> json() {
    return lines().stream().map(JSON::readTree).toList();
  }

  /**
   * The parsed lines of one event.
   *
   * @param event the event name
   * @return its lines, in order
   */
  public List<JsonNode> events(String event) {
    return json().stream().filter(n -> n.path("event").asString().equals(event)).toList();
  }

  /** Forgets the lines so far. */
  public synchronized void clear() {
    lines.clear();
  }

  @Override
  public void close() {
    root().detachAppender(this);
    stop();
    LogSettings.apply(Level.INFO);
  }
}
