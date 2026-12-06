package org.openfitnessframework.off.catalogue.store;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;

/** Embedded PostgreSQL with freshly migrated databases for the store tests. */
public final class TestDatabase implements AutoCloseable {

  private static final AtomicInteger COUNTER = new AtomicInteger();

  private final EmbeddedPostgres postgres;

  public TestDatabase() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  /** A new, migrated database; the caller closes the pool. */
  public HikariDataSource newDatabase() throws SQLException {
    String name = "store_" + COUNTER.incrementAndGet();
    try (Connection connection = postgres.getPostgresDatabase().getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("CREATE DATABASE " + name);
    }
    HikariDataSource pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name,
                "postgres",
                null));
    Migrations.migrate(pool);
    return pool;
  }

  @Override
  public void close() throws IOException {
    postgres.close();
  }
}
