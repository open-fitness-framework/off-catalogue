package org.openfitnessframework.off.catalogue.e2e.perf;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * The test environment's PostgreSQL as the run sees it on its published port. The run's own
 * connections carry the application name {@value #APPLICATION_NAME}, so that the plan gate never
 * counts them.
 *
 * @param url the JDBC URL
 * @param user the user (the test environment's, a superuser)
 * @param password the recognisable test password of the test environment
 */
record Database(String url, String user, String password) {

  /** The application name of the run's own connections. */
  static final String APPLICATION_NAME = "ofc-perf-run";

  Connection connect() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", user);
    properties.setProperty("password", password);
    properties.setProperty("ApplicationName", APPLICATION_NAME);
    return DriverManager.getConnection(url, properties);
  }

  /** Runs one statement in its own connection. */
  void execute(String sql) throws SQLException {
    try (Connection c = connect();
        Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }

  /** The rows of a query, each column as text. */
  List<List<String>> query(String sql) throws SQLException {
    try (Connection c = connect();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      int columns = rs.getMetaData().getColumnCount();
      List<List<String>> rows = new ArrayList<>();
      while (rs.next()) {
        List<String> row = new ArrayList<>(columns);
        for (int i = 1; i <= columns; i++) {
          String value = rs.getString(i);
          row.add(value == null ? "<null>" : value);
        }
        rows.add(row);
      }
      return rows;
    }
  }
}
