package org.openfitnessframework.off.catalogue.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.jwks.TestJwks;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;

/** The {@code storage} and {@code gateway-jwks} checks. */
class ComponentChecksTest {

  @TempDir Path root;

  /** A clock the test moves by hand. */
  static final class MutableClock extends Clock {
    private volatile Instant now = Instant.parse("2026-12-06T12:00:00Z");

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Test
  void storageIsUpWhileTheBlobStoreCanBeUsed() throws Exception {
    StorageHealth storage = new StorageHealth(new FileBlobStore(root));
    assertThat(storage.name()).isEqualTo("storage");
    assertThat(storage.critical()).isTrue();
    storage.check();

    Files.delete(root.resolve("tmp"));
    assertThatThrownBy(storage::check)
        .isInstanceOfSatisfying(
            ComponentDownException.class,
            e -> assertThat(e.error()).isEqualTo("File blob store directory missing"));
  }

  @Test
  void gatewayJwksIsUpWhileTheCacheHoldsACopyYoungerThanTheMaxAge() throws Exception {
    KeyPair key = TestJwks.ec();
    byte[] document =
        TestJwks.set(TestJwks.ecJwk((ECPublicKey) key.getPublic(), "k1"))
            .getBytes(StandardCharsets.UTF_8);
    MutableClock clock = new MutableClock();
    try (JwksCache cache =
        new JwksCache(
            () -> document,
            "http://gateway.test/jwks.json",
            "gateway",
            clock,
            JwksCache.Settings.withMaxAge(Duration.ofMinutes(10)))) {
      GatewayJwksHealth jwks = new GatewayJwksHealth(cache);
      assertThat(jwks.name()).isEqualTo("gateway-jwks");
      assertThat(jwks.critical()).isFalse();

      // Nothing fetched yet
      assertThatThrownBy(jwks::check)
          .isInstanceOfSatisfying(
              ComponentDownException.class,
              e ->
                  assertThat(e.error()).isEqualTo("no gateway JWKS copy younger than the max age"));

      assertThat(cache.refresh()).isTrue();
      jwks.check();

      clock.advance(Duration.ofMinutes(9));
      jwks.check();

      clock.advance(Duration.ofMinutes(1));
      assertThatThrownBy(jwks::check).isInstanceOf(ComponentDownException.class);
    }
  }

  @Test
  void onlyAConnectWithoutASpecificCauseIsATimeout() {
    assertThat(DatabaseHealth.noConnectionInTime(new java.sql.SQLException("x", "08001")))
        .isFalse();
    assertThat(DatabaseHealth.noConnectionInTime(new java.sql.SQLTransientConnectionException("x")))
        .isTrue();
    assertThat(
            DatabaseHealth.noConnectionInTime(
                new java.sql.SQLTransientConnectionException(
                    "x", null, new java.sql.SQLException("y", "08001"))))
        .isFalse();
    assertThat(
            DatabaseHealth.noConnectionInTime(
                new java.sql.SQLTransientConnectionException(
                    "x", null, new java.sql.SQLException("y", "28P01"))))
        .isFalse();
    assertThat(
            DatabaseHealth.noConnectionInTime(
                new java.sql.SQLTransientConnectionException(
                    "x", null, new java.sql.SQLException("y", "08003"))))
        .isTrue();
    assertThat(
            DatabaseHealth.noConnectionInTime(
                new java.sql.SQLTransientConnectionException(
                    "x", null, new java.sql.SQLException("y"))))
        .isTrue();
  }
}
