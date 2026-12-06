package org.openfitnessframework.off.catalogue.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;

/** Creates the connection pool of the catalogue. */
public final class Database {

  /** Time limit for getting a connection from the pool, also used by the readiness probe. */
  public static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(2);

  private static final int MAXIMUM_POOL_SIZE = 10;

  private Database() {}

  /**
   * Creates a pool that does not connect at creation time: the catalogue starts even while
   * PostgreSQL is unreachable, and the readiness probe reports it.
   *
   * @param settings connection settings
   * @return a new pool; the caller closes it
   */
  public static HikariDataSource pool(DatabaseSettings settings) {
    HikariConfig config = new HikariConfig();
    config.setPoolName("ofc-db");
    config.setJdbcUrl(settings.url());
    if (settings.user() != null) {
      config.setUsername(settings.user());
    }
    if (settings.password() != null) {
      config.setPassword(settings.password());
    }
    config.setMaximumPoolSize(MAXIMUM_POOL_SIZE);
    config.setMinimumIdle(1);
    config.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
    config.setValidationTimeout(CONNECTION_TIMEOUT.toMillis());
    // Negative: never fail at startup, connect on demand
    config.setInitializationFailTimeout(-1);
    config.addDataSourceProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT.toSeconds()));
    config.addDataSourceProperty("socketTimeout", "30");
    config.addDataSourceProperty("ApplicationName", "ofc");
    return new HikariDataSource(config);
  }
}
