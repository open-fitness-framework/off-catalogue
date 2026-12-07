package org.openfitnessframework.off.catalogue.server.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PROJ-13 AC-1, AC-4, AC-5, EC-5: the shape of a line. */
class JsonLineEncoderTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String OFC = "org.openfitnessframework.off.catalogue.server.Test";

  private static LoggingEvent event(String logger, Level level, String message, Object... args) {
    LoggerContext context = (LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory();
    LoggingEvent event =
        new LoggingEvent(
            "fqcn",
            context.getLogger(logger),
            level,
            message,
            null,
            args.length == 0 ? null : args);
    event.setTimeStamp(1_796_632_254_123L);
    return event;
  }

  private static JsonNode parse(LoggingEvent event) {
    String line = JsonLineEncoder.line(event);
    assertThat(line).endsWith("\n").doesNotContain("\n\n");
    assertThat(line.substring(0, line.length() - 1)).doesNotContain("\n");
    return JSON.readTree(line);
  }

  @Test
  void writesTsLevelEventAndTypedFields() {
    LoggingEvent event = event(OFC, Level.INFO, "artifact.stored");
    event.addKeyValuePair(new KeyValuePair("digest", "ab12"));
    event.addKeyValuePair(new KeyValuePair("size", 42L));
    event.addKeyValuePair(new KeyValuePair("ratio", 0.5));
    event.addKeyValuePair(new KeyValuePair("critical", true));
    event.addKeyValuePair(new KeyValuePair("pseudonym", null));
    event.addKeyValuePair(new KeyValuePair("codes", List.of("A", "B")));
    event.addKeyValuePair(new KeyValuePair("big", new BigDecimal("12.50")));
    event.addKeyValuePair(new KeyValuePair("nan", Double.NaN));
    event.addKeyValuePair(new KeyValuePair("inf", Float.POSITIVE_INFINITY));
    event.addKeyValuePair(new KeyValuePair("small", 1.5f));
    event.setMDCPropertyMap(Map.of("requestId", "r-1", "publisher", "sub-1"));

    JsonNode line = parse(event);

    assertThat(line.propertyNames())
        .startsWith("ts", "level", "event", "requestId", "publisher", "digest");
    assertThat(line.path("ts").asString()).isEqualTo("2026-12-07T08:30:54.123Z");
    assertThat(line.path("level").asString()).isEqualTo("INFO");
    assertThat(line.path("event").asString()).isEqualTo("artifact.stored");
    assertThat(line.path("requestId").asString()).isEqualTo("r-1");
    assertThat(line.path("publisher").asString()).isEqualTo("sub-1");
    assertThat(line.path("size").isIntegralNumber()).isTrue();
    assertThat(line.path("size").asLong()).isEqualTo(42);
    assertThat(line.path("ratio").asDouble()).isEqualTo(0.5);
    assertThat(line.path("critical").isBoolean()).isTrue();
    assertThat(line.path("pseudonym").isNull()).isTrue();
    assertThat(line.path("codes").isArray()).isTrue();
    assertThat(line.path("codes").get(1).asString()).isEqualTo("B");
    assertThat(line.path("big").isNumber()).isTrue();
    assertThat(line.path("nan").asString()).isEqualTo("NaN");
    assertThat(line.path("inf").asString()).isEqualTo("Infinity");
    assertThat(line.path("small").asDouble()).isEqualTo(1.5);
    assertThat(line.has("message")).isFalse();
  }

  @Test
  void escapesEveryStringIntoValidJson() {
    String sub = "q\"b\\s/é中😀\n\r\t\u0001 ";
    LoggingEvent event = event(OFC, Level.INFO, "ownership.reassigned");
    event.addKeyValuePair(new KeyValuePair("newPublisher", sub));
    event.addKeyValuePair(new KeyValuePair("lone", "x\ud800y"));
    event.setMDCPropertyMap(Map.of("publisher", sub));

    JsonNode line = parse(event);

    assertThat(line.path("newPublisher").asString()).isEqualTo(sub);
    assertThat(line.path("publisher").asString()).isEqualTo(sub);
    assertThat(line.path("lone").asString()).hasSize(3);
  }

  @Test
  void anExceptionGivesItsClassAndTheTrace() {
    IllegalStateException cause = new IllegalStateException("inner");
    RuntimeException thrown = new RuntimeException("outer", cause);
    thrown.addSuppressed(new IllegalArgumentException("suppressed"));
    LoggingEvent event = event(OFC, Level.ERROR, "request.failed");
    event.setThrowableProxy(new ch.qos.logback.classic.spi.ThrowableProxy(thrown));

    JsonNode line = parse(event);

    assertThat(line.path("error").asString()).isEqualTo("java.lang.RuntimeException");
    assertThat(line.path("stackTrace").asString())
        .startsWith("java.lang.RuntimeException: outer\n\tat ")
        .contains("Suppressed: java.lang.IllegalArgumentException: suppressed")
        .contains("Caused by: java.lang.IllegalStateException: inner")
        .contains("more\n");
  }

  @Test
  void aLibraryLineIsLibraryLogWithLoggerAndMessageButNoTrace() {
    LoggingEvent event = event("org.eclipse.jetty.server.Server", Level.WARN, "Failed {} times", 3);
    event.setThrowableProxy(
        new ch.qos.logback.classic.spi.ThrowableProxy(new java.io.IOException("x")));
    event.addKeyValuePair(new KeyValuePair("ignored", "kv"));

    JsonNode line = parse(event);

    assertThat(line.path("event").asString()).isEqualTo("library.log");
    assertThat(line.path("logger").asString()).isEqualTo("org.eclipse.jetty.server.Server");
    assertThat(line.path("message").asString()).isEqualTo("Failed 3 times");
    assertThat(line.path("error").asString()).isEqualTo("java.io.IOException");
    assertThat(line.has("stackTrace")).isFalse();
    assertThat(line.has("ignored")).isFalse();
  }

  @Test
  void encodesUtf8WithoutHeaderOrFooter() {
    JsonLineEncoder encoder = new JsonLineEncoder();
    LoggingEvent event = event(OFC, Level.INFO, "server.stopping");

    assertThat(encoder.headerBytes()).isEmpty();
    assertThat(encoder.footerBytes()).isEmpty();
    assertThat(new String(encoder.encode(event), StandardCharsets.UTF_8))
        .isEqualTo(JsonLineEncoder.line(event));
    assertThat(JsonLineEncoder.isOfc("org.openfitnessframework.off.catalogue")).isTrue();
    assertThat(JsonLineEncoder.isOfc("org.openfitnessframework.off.catalogueX")).isFalse();
    assertThat(JsonLineEncoder.isOfc(null)).isFalse();
  }
}
