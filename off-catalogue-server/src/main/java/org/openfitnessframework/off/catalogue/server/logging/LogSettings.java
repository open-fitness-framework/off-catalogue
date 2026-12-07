package org.openfitnessframework.off.catalogue.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/**
 * The log level and target of the {@code ofc} commands (PROJ-13 AC-2, AC-5, AC-6): {@code
 * OFC_LOG_LEVEL} ({@code ERROR}, {@code WARN}, {@code INFO} or {@code DEBUG}, default {@code INFO})
 * for the OFC's own events; libraries never below {@code WARN}.
 */
public final class LogSettings {

  /** Environment variable with the level. */
  public static final String ENV = "OFC_LOG_LEVEL";

  /** System property that {@code logback.xml} reads for the console target. */
  public static final String TARGET_PROPERTY = "ofc.log.target";

  /**
   * System property that {@code logback.xml} reads for the appender ({@code ASYNC} or {@code
   * CONSOLE}).
   */
  public static final String APPENDER_PROPERTY = "ofc.log.appender";

  private static final Set<String> LEVELS = Set.of("ERROR", "WARN", "INFO", "DEBUG");

  private LogSettings() {}

  /**
   * Parses the level.
   *
   * @param value the value of {@code OFC_LOG_LEVEL}, or null for the default
   * @return the level
   * @throws IllegalArgumentException if the value is none of the four levels
   */
  public static Level parse(@Nullable String value) {
    if (value == null || value.isEmpty()) {
      return Level.INFO;
    }
    if (!LEVELS.contains(value.toUpperCase(Locale.ROOT))) {
      throw new IllegalArgumentException("Invalid " + ENV + ": use ERROR, WARN, INFO or DEBUG.");
    }
    return Level.toLevel(value.toUpperCase(Locale.ROOT));
  }

  /**
   * Applies the level: the OFC's loggers at it, every other logger at {@code WARN} or, for {@code
   * ERROR}, at {@code ERROR}.
   *
   * @param level the level
   */
  public static void apply(Level level) {
    if (!(LoggerFactory.getLogger(JsonLineEncoder.OFC_LOGGERS) instanceof Logger ofc)
        || !(LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) instanceof Logger root)) {
      // Not Logback (e.g. a test runtime with another binding): nothing to set
      return;
    }
    ofc.setLevel(level);
    root.setLevel(level.isGreaterOrEqual(Level.WARN) ? level : Level.WARN);
  }

  /**
   * Chooses where the log lines go, before the first line is written: stdout for {@code ofc serve},
   * stderr for every other command, so that their stdout carries only results.
   *
   * @param args the command line
   */
  public static void chooseTarget(String[] args) {
    boolean serve = args.length > 0 && "serve".equals(args[0]);
    System.setProperty(TARGET_PROPERTY, serve ? "System.out" : "System.err");
    // A command's last lines must not be lost at exit; the server never blocks on its output
    System.setProperty(APPENDER_PROPERTY, serve ? "ASYNC" : "CONSOLE");
  }
}
