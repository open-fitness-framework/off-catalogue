package org.openfitnessframework.off.catalogue.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

class DatabaseTest {

  @Test
  void createsThePoolWithoutConnecting() {
    // Nothing listens on this host: creating the pool must still succeed
    try (HikariDataSource pool =
        Database.pool(new DatabaseSettings("jdbc:postgresql://db.invalid:5432/ofc", null, null))) {
      assertThat(pool.getUsername()).isNull();
      assertThat(pool.getPassword()).isNull();
      assertThat(pool.getConnectionTimeout()).isEqualTo(Database.CONNECTION_TIMEOUT.toMillis());
      assertThat(pool.getInitializationFailTimeout()).isNegative();
    }
  }

  @Test
  void passesUserAndPassword() {
    try (HikariDataSource pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://db.invalid/ofc", "ofc", "test-only-password"))) {
      assertThat(pool.getUsername()).isEqualTo("ofc");
      assertThat(pool.getPassword()).isEqualTo("test-only-password");
    }
  }
}
