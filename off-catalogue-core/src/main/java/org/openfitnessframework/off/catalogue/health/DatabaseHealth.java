package org.openfitnessframework.off.catalogue.health;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Objects;
import javax.sql.DataSource;
import org.openfitnessframework.off.catalogue.db.Migrations;

/**
 * Component {@code db} (critical): {@code SELECT 1} answers within the time limit, and the newest
 * migration of this build is recorded as applied in Flyway's history table.
 */
public final class DatabaseHealth implements HealthCheck {

  /** The component's name. */
  public static final String NAME = "db";

  /** SQL state of a statement cancelled by its query timeout. */
  private static final String QUERY_CANCELED = "57014";

  private final DataSource dataSource;
  private final int queryTimeoutSeconds;
  private final String latestVersion;

  /**
   * Creates the check for the newest migration of this build.
   *
   * @param dataSource the pool
   */
  public DatabaseHealth(DataSource dataSource) {
    this(dataSource, HealthChecks.TIMEOUT, Migrations.LATEST_VERSION);
  }

  /**
   * Creates the check.
   *
   * @param dataSource the pool
   * @param queryTimeout time limit of each query, at least one second
   * @param latestVersion the migration version that must be applied
   */
  public DatabaseHealth(DataSource dataSource, Duration queryTimeout, String latestVersion) {
    this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    this.queryTimeoutSeconds = (int) Math.max(1, queryTimeout.toSeconds());
    this.latestVersion = Objects.requireNonNull(latestVersion, "latestVersion");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return true;
  }

  @Override
  public void check() throws ComponentDownException {
    try (Connection connection = dataSource.getConnection()) {
      try (Statement statement = connection.createStatement()) {
        statement.setQueryTimeout(queryTimeoutSeconds);
        try (ResultSet one = statement.executeQuery("SELECT 1")) {
          if (!one.next() || one.getInt(1) != 1) {
            throw new ComponentDownException("SELECT 1 returned no row");
          }
        }
      }
      if (!latestMigrationApplied(connection)) {
        throw new ComponentDownException("migration " + latestVersion + " not applied");
      }
    } catch (SQLTimeoutException e) {
      throw new ComponentDownException(ComponentResult.TIMEOUT);
    } catch (SQLException e) {
      if (QUERY_CANCELED.equals(e.getSQLState()) || noConnectionInTime(e)) {
        // The query timeout cancels the statement; the pool's time limit ends a hanging connect
        throw new ComponentDownException(ComponentResult.TIMEOUT);
      }
      // The SQL state only: messages may contain host names
      throw new ComponentDownException("database error (SQL state " + e.getSQLState() + ")");
    }
  }

  /**
   * The pool gave up waiting for a connection without a more specific cause (refused, unknown host
   * or wrong credentials): the database does not answer in time.
   */
  static boolean noConnectionInTime(SQLException e) {
    if (!(e instanceof SQLTransientConnectionException)) {
      return false;
    }
    if (!(e.getCause() instanceof SQLException cause)) {
      return true;
    }
    String state = cause.getSQLState();
    return state == null
        || !(state.equals("08001") || state.equals("08004") || state.startsWith("28"));
  }

  private boolean latestMigrationApplied(Connection connection) throws SQLException {
    try (PreparedStatement table =
        connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
      table.setQueryTimeout(queryTimeoutSeconds);
      table.setString(1, Migrations.HISTORY_TABLE);
      try (ResultSet exists = table.executeQuery()) {
        if (!exists.next() || !exists.getBoolean(1)) {
          return false;
        }
      }
    }
    // The history table has a handful of rows: no index needed
    try (PreparedStatement applied =
        connection.prepareStatement(
            "SELECT EXISTS (SELECT 1 FROM "
                + Migrations.HISTORY_TABLE
                + " WHERE version = ? AND success)")) {
      applied.setQueryTimeout(queryTimeoutSeconds);
      applied.setString(1, latestVersion);
      try (ResultSet rows = applied.executeQuery()) {
        return rows.next() && rows.getBoolean(1);
      }
    }
  }
}
