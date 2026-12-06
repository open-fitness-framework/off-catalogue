package org.openfitnessframework.off.catalogue.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tells whether the database can be used: a connection is available and answers within the time
 * limit. Reports no details, so that nothing about the database leaks to callers.
 */
public final class DatabaseReadiness {

  private static final Logger LOG = LoggerFactory.getLogger(DatabaseReadiness.class);

  private final DataSource dataSource;
  private final int timeoutSeconds;

  /**
   * Creates a probe for the given pool.
   *
   * @param dataSource the pool to check
   * @param timeout time limit for the validity check, at least one second
   */
  public DatabaseReadiness(DataSource dataSource, Duration timeout) {
    this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    this.timeoutSeconds = (int) Math.max(1, timeout.toSeconds());
  }

  /** Returns {@code true} if a connection could be obtained and is valid. */
  public boolean isReady() {
    try (Connection connection = dataSource.getConnection()) {
      return connection.isValid(timeoutSeconds);
    } catch (SQLException e) {
      // The SQL state only: messages may contain host names
      LOG.warn("db.unavailable sqlState={}", e.getSQLState());
      return false;
    }
  }
}
