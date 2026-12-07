package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.slf4j.LoggerFactory;

class HealthTokenTest {

  @TempDir Path dir;

  /** Generated per test run, never a fixed value. */
  private final String token = UUID.randomUUID().toString();

  private ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void attach() {
    logs.start();
    ((Logger) LoggerFactory.getLogger(HealthToken.class)).addAppender(logs);
  }

  @AfterEach
  void detach() {
    ((Logger) LoggerFactory.getLogger(HealthToken.class)).detachAppender(logs);
  }

  private String messages() {
    return String.join("\n", logs.list.stream().map(LogEvents::text).toList());
  }

  @Test
  void readsTheTokenFromTheFileWithoutTheLineEnd() throws IOException {
    Path file = dir.resolve("health-token");
    Files.writeString(file, token + "\r\n");

    HealthToken loaded = HealthToken.load(file, null);

    assertThat(loaded.configured()).isTrue();
    assertThat(loaded.accepts("Bearer " + token)).isTrue();
    assertThat(loaded.accepts("Bearer " + token + "\r\n")).isFalse();
    assertThat(loaded.accepts(null)).isFalse();
    assertThat(loaded.toString()).doesNotContain(token);
    assertThat(messages()).doesNotContain(token);
  }

  @Test
  void refusesTheEnvironmentVariableAndReadsOnlyTheFile() throws IOException {
    Path file = dir.resolve("health-token");
    Files.writeString(file, token);
    String fromEnvironment = "env-" + UUID.randomUUID();

    HealthToken loaded = HealthToken.load(file, fromEnvironment);

    assertThat(loaded.accepts("Bearer " + fromEnvironment)).isFalse();
    assertThat(loaded.accepts("Bearer " + token)).isTrue();
    assertThat(logs.list)
        .anySatisfy(event -> {
          assertThat(event.getLevel().toString()).isEqualTo("ERROR");
          assertThat(LogEvents.text(event)).startsWith("health.token_env_refused");
        });
    assertThat(messages()).doesNotContain(fromEnvironment).doesNotContain(token);
  }

  @Test
  void theEnvironmentVariableAloneLeavesHealthClosed() {
    HealthToken loaded = HealthToken.load(null, token);

    assertThat(loaded.configured()).isFalse();
    assertThat(loaded.accepts("Bearer " + token)).isFalse();
    assertThat(messages()).contains("health.token_env_refused").doesNotContain(token);
  }

  @Test
  void aMissingUnreadableOrEmptyFileLeavesHealthClosed() throws IOException {
    assertThat(HealthToken.load(null, null).configured()).isFalse();
    assertThat(messages()).contains("health.token_not_configured");

    assertThat(HealthToken.load(dir.resolve("missing"), null).configured()).isFalse();
    assertThat(HealthToken.load(dir, null).configured()).isFalse();
    assertThat(messages()).contains("health.token_unreadable");

    Path empty = dir.resolve("empty");
    Files.writeString(empty, "\n");
    assertThat(HealthToken.load(empty, null).configured()).isFalse();
    assertThat(HealthToken.none().accepts("Bearer ")).isFalse();
    assertThat(HealthToken.none().toString()).isEqualTo("HealthToken[none]");
  }

  @Test
  void anEmptyTokenIsRefused() {
    assertThatThrownBy(() -> HealthToken.of("")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void buildInfoComesFromTheImageEnvironment() {
    assertThat(BuildInfo.fromEnvironment(Map.of("OFC_VERSION", "0.4.0", "OFC_GIT_COMMIT", "abc")))
        .isEqualTo(new BuildInfo("0.4.0", "abc"));
    BuildInfo outside = BuildInfo.fromEnvironment(Map.of("OFC_VERSION", " "));
    assertThat(outside.version()).isNotBlank();
    assertThat(outside.commit()).isEqualTo("unknown");
  }
}
