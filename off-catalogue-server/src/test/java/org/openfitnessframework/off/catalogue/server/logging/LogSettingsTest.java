package org.openfitnessframework.off.catalogue.server.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** PROJ-13 AC-2, AC-5, AC-6, AC-7, EC-1: levels, target and the request context. */
class LogSettingsTest {

  @AfterEach
  void restore() {
    LogSettings.apply(Level.INFO);
    System.clearProperty(LogSettings.TARGET_PROPERTY);
    System.clearProperty(LogSettings.APPENDER_PROPERTY);
    MDC.clear();
  }

  private static Level level(String name) {
    return ((Logger) LoggerFactory.getLogger(name)).getLevel();
  }

  @Test
  void parsesTheFourLevelsAndDefaultsToInfo() {
    assertThat(LogSettings.parse(null)).isEqualTo(Level.INFO);
    assertThat(LogSettings.parse("")).isEqualTo(Level.INFO);
    assertThat(LogSettings.parse("ERROR")).isEqualTo(Level.ERROR);
    assertThat(LogSettings.parse("WARN")).isEqualTo(Level.WARN);
    assertThat(LogSettings.parse("INFO")).isEqualTo(Level.INFO);
    assertThat(LogSettings.parse("DEBUG")).isEqualTo(Level.DEBUG);
    for (String invalid : new String[] {"TRACE", "verbose", "OFF", "ALL", "2"}) {
      assertThatThrownBy(() -> LogSettings.parse(invalid))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("OFC_LOG_LEVEL");
    }
  }

  @Test
  void librariesStayAtWarnOrAbove() {
    LogSettings.apply(Level.DEBUG);
    assertThat(level(JsonLineEncoder.OFC_LOGGERS)).isEqualTo(Level.DEBUG);
    assertThat(level(org.slf4j.Logger.ROOT_LOGGER_NAME)).isEqualTo(Level.WARN);

    LogSettings.apply(Level.ERROR);
    assertThat(level(JsonLineEncoder.OFC_LOGGERS)).isEqualTo(Level.ERROR);
    assertThat(level(org.slf4j.Logger.ROOT_LOGGER_NAME)).isEqualTo(Level.ERROR);
  }

  @Test
  void serveLogsToStdoutTheCommandsToStderr() {
    LogSettings.chooseTarget(new String[] {"serve"});
    assertThat(System.getProperty(LogSettings.TARGET_PROPERTY)).isEqualTo("System.out");
    assertThat(System.getProperty(LogSettings.APPENDER_PROPERTY)).isEqualTo("ASYNC");

    for (String[] args : new String[][] {{"migrate"}, {"ownership", "reassign"}, {"version"}, {}}) {
      LogSettings.chooseTarget(args);
      assertThat(System.getProperty(LogSettings.TARGET_PROPERTY)).isEqualTo("System.err");
      assertThat(System.getProperty(LogSettings.APPENDER_PROPERTY)).isEqualTo("CONSOLE");
    }
  }

  @Test
  void requestIdsAreTakenOverOnlyWhenValid() {
    assertThat(RequestContext.requestId("abc-1.2_Z")).isEqualTo("abc-1.2_Z");
    assertThat(RequestContext.requestId("x".repeat(128))).isEqualTo("x".repeat(128));
    for (String invalid : new String[] {"", "x".repeat(129), "a b", "a/b", "ä", "a\nb"}) {
      String generated = RequestContext.requestId(invalid);
      assertThat(generated).isNotEqualTo(invalid).matches("[0-9a-f-]{36}");
    }
    assertThat(RequestContext.requestId(null)).matches("[0-9a-f-]{36}");
  }

  @Test
  void theContextIsSetAndCleared() {
    MDC.put("left", "over");
    RequestContext.begin("r-1");
    assertThat(MDC.get("left")).isNull();
    RequestContext.publisher("sub");
    assertThat(MDC.get(RequestContext.REQUEST_ID)).isEqualTo("r-1");
    assertThat(MDC.get(RequestContext.PUBLISHER)).isEqualTo("sub");
    RequestContext.end();
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }
}
