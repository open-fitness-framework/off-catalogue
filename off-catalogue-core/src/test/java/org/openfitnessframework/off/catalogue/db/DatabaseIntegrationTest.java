package org.openfitnessframework.off.catalogue.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.health.ComponentDownException;
import org.openfitnessframework.off.catalogue.health.DatabaseHealth;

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
  void theNewestMigrationConstantMatchesTheMigrationFiles() throws Exception {
    Path directory =
        Path.of(
            Objects.requireNonNull(Migrations.class.getClassLoader().getResource("db/migration"))
                .toURI());
    Pattern name = Pattern.compile("V(\\d+)__.+\\.sql");
    int newest;
    try (Stream<Path> files = Files.list(directory)) {
      newest =
          files
              .map(file -> name.matcher(file.getFileName().toString()))
              .filter(Matcher::matches)
              .mapToInt(matcher -> Integer.parseInt(matcher.group(1)))
              .max()
              .orElseThrow();
    }
    assertThat(Migrations.LATEST_VERSION).isEqualTo(String.valueOf(newest));
  }

  @Test
  void dbIsUpOnlyOnceTheNewestMigrationIsApplied() throws Exception {
    createDatabase("health");
    try (HikariDataSource pool = Database.pool(settings("health"))) {
      DatabaseHealth db = new DatabaseHealth(pool);
      assertThat(db.name()).isEqualTo("db");
      assertThat(db.critical()).isTrue();

      // Before ofc migrate: no history table
      assertThatThrownBy(db::check)
          .isInstanceOfSatisfying(
              ComponentDownException.class,
              e ->
                  assertThat(e.error())
                      .isEqualTo("migration " + Migrations.LATEST_VERSION + " not applied"));

      Migrations.migrate(pool);
      db.check();

      // A build with a newer migration than the database has
      DatabaseHealth newer = new DatabaseHealth(pool, Duration.ofSeconds(3), "999");
      assertThatThrownBy(newer::check)
          .isInstanceOfSatisfying(
              ComponentDownException.class,
              e -> assertThat(e.error()).isEqualTo("migration 999 not applied"));
    }
  }

  @Test
  void dbIsDownWhenAMigrationFailed() throws Exception {
    createDatabase("failed_migration");
    try (HikariDataSource pool = Database.pool(settings("failed_migration"))) {
      Migrations.migrate(pool);
      try (Connection connection = pool.getConnection();
          Statement statement = connection.createStatement()) {
        statement.execute(
            "UPDATE flyway_schema_history SET success = false WHERE version = '"
                + Migrations.LATEST_VERSION
                + "'");
      }
      assertThatThrownBy(new DatabaseHealth(pool)::check)
          .isInstanceOf(ComponentDownException.class);
    }
  }

  @Test
  void dbIsDownWithoutDetailsWhenPostgresIsUnreachable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    DatabaseSettings unreachable =
        new DatabaseSettings(
            "jdbc:postgresql://localhost:" + closedPort + "/ofc", "ofc", "test-only-password");
    try (HikariDataSource pool = Database.pool(unreachable)) {
      long start = System.nanoTime();
      assertThatThrownBy(new DatabaseHealth(pool)::check)
          .isInstanceOfSatisfying(
              ComponentDownException.class,
              e ->
                  assertThat(e.error())
                      .startsWith("database error (SQL state ")
                      .doesNotContain("localhost")
                      .doesNotContain("test-only-password"));
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }
  }

  @Test
  void aDatabaseThatDoesNotAnswerIsATimeout() throws IOException {
    // Accepts connections (the kernel's backlog) but never answers the startup packet
    try (ServerSocket silent = new ServerSocket(0)) {
      DatabaseSettings hanging =
          new DatabaseSettings(
              "jdbc:postgresql://localhost:" + silent.getLocalPort() + "/ofc", "ofc", null);
      try (HikariDataSource pool = Database.pool(hanging)) {
        long start = System.nanoTime();
        assertThatThrownBy(new DatabaseHealth(pool)::check)
            .isInstanceOfSatisfying(
                ComponentDownException.class, e -> assertThat(e.error()).isEqualTo("timeout"));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
      }
    }
  }

  @Test
  void aQueryTimeoutIsReportedAsTimeout() throws Exception {
    createDatabase("locked");
    try (HikariDataSource pool = Database.pool(settings("locked"))) {
      Migrations.migrate(pool);
      // Hold an exclusive lock on the history table: the check's query waits and times out
      try (Connection holder = pool.getConnection();
          Statement lock = holder.createStatement()) {
        holder.setAutoCommit(false);
        lock.execute("LOCK TABLE flyway_schema_history IN ACCESS EXCLUSIVE MODE");
        long start = System.nanoTime();
        assertThatThrownBy(new DatabaseHealth(pool, Duration.ofSeconds(1), "1")::check)
            .isInstanceOfSatisfying(
                ComponentDownException.class, e -> assertThat(e.error()).isEqualTo("timeout"));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        holder.rollback();
      }
    }
  }
}
