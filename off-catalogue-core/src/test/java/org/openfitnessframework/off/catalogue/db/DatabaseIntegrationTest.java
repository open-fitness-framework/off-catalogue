package org.openfitnessframework.off.catalogue.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Runs the migrations against a real PostgreSQL from the embedded binaries (no Docker), the same
 * major version as the CI test environment.
 */
class DatabaseIntegrationTest {

  private static EmbeddedPostgres postgres;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private static DatabaseSettings settings(String database) {
    return new DatabaseSettings(
        "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + database, "postgres", null);
  }

  private static void createDatabase(String name) throws SQLException {
    try (Connection connection = postgres.getPostgresDatabase().getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("CREATE DATABASE " + name);
    }
  }

  @Test
  void appliesTheMigrationsOnceAndRecordsThemInTheSchemaHistory() throws SQLException {
    createDatabase("migrations");
    try (HikariDataSource pool = Database.pool(settings("migrations"))) {
      assertThat(Migrations.migrate(pool)).isPositive();
      assertThat(Migrations.migrate(pool)).isZero();

      try (Connection connection = pool.getConnection();
          Statement statement = connection.createStatement();
          ResultSet rows =
              statement.executeQuery(
                  "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank")) {
        assertThat(rows.next()).isTrue();
        assertThat(rows.getString("version")).isEqualTo("1");
        assertThat(rows.getBoolean("success")).isTrue();
      }
    }
  }

  @Test
  void isReadyWhenPostgresAnswers() throws SQLException {
    createDatabase("ready");
    try (HikariDataSource pool = Database.pool(settings("ready"))) {
      assertThat(new DatabaseReadiness(pool, Duration.ofSeconds(2)).isReady()).isTrue();
    }
  }

  @Test
  void isNotReadyWhenPostgresIsUnreachable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    DatabaseSettings unreachable =
        new DatabaseSettings(
            "jdbc:postgresql://localhost:" + closedPort + "/ofc", "ofc", "test-only-password");
    try (HikariDataSource pool = Database.pool(unreachable)) {
      long start = System.nanoTime();
      assertThat(new DatabaseReadiness(pool, Duration.ZERO).isReady()).isFalse();
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }
  }
}
