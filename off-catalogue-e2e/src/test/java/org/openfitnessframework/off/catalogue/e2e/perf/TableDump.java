package org.openfitnessframework.off.catalogue.e2e.perf;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every row of every catalogue table as text, for the comparison of AC-5. Times the OFC sets when
 * it stores, withdraws or deletes are compared only as present or absent; the times of the
 * documents (issued, valid, assessment ended) are compared exactly. Byte columns are compared by
 * their MD5. New tables and columns of later migrations are included without a change here.
 */
final class TableDump {

  /** Time columns that come from the documents, not from the OFC's clock. */
  static final Set<String> DOCUMENT_TIMES =
      Set.of("issued_at", "valid_from", "valid_until", "assessment_ended_at");

  private TableDump() {}

  /**
   * Reads every catalogue table.
   *
   * @param db the database
   * @return per table its rows, sorted
   * @throws SQLException if a query fails
   */
  static Map<String, List<String>> read(Database db) throws SQLException {
    Map<String, List<String>> tables = new LinkedHashMap<>();
    Map<String, List<String>> expressions = new LinkedHashMap<>();
    for (List<String> column :
        db.query(
            "SELECT c.table_name, c.column_name, c.data_type FROM information_schema.columns c"
                + " JOIN pg_tables t ON t.tablename = c.table_name AND t.schemaname = c.table_schema"
                + " WHERE c.table_schema = 'public' AND c.table_name <> '"
                + Seeder.FLYWAY
                + "' ORDER BY c.table_name, c.ordinal_position")) {
      String table = column.get(0);
      String name = "\"" + column.get(1) + "\"";
      String type = column.get(2);
      String expression;
      if (type.startsWith("timestamp") && !DOCUMENT_TIMES.contains(column.get(1))) {
        expression = "CASE WHEN " + name + " IS NULL THEN 'null' ELSE 'set' END";
      } else if (type.equals("bytea")) {
        expression = "md5(" + name + ")";
      } else {
        expression = "coalesce(" + name + "::text, 'null')";
      }
      expressions.computeIfAbsent(table, t -> new ArrayList<>()).add(expression);
    }
    for (Map.Entry<String, List<String>> e : expressions.entrySet()) {
      String select = String.join(" || ' | ' || ", e.getValue());
      List<String> rows = new ArrayList<>();
      for (List<String> row :
          db.query("SELECT " + select + " AS r FROM " + e.getKey() + " ORDER BY 1")) {
        rows.add(row.get(0));
      }
      tables.put(e.getKey(), rows);
    }
    return tables;
  }

  /**
   * The differences between two dumps, at most a few rows per table.
   *
   * @param api the rows the OFC stored through the API
   * @param seeded the rows the seeder wrote
   * @return one line per difference; empty if equal
   */
  static List<String> differences(Map<String, List<String>> api, Map<String, List<String>> seeded) {
    List<String> out = new ArrayList<>();
    for (String table : api.keySet()) {
      List<String> a = api.get(table);
      List<String> b = seeded.getOrDefault(table, List.of());
      if (a.equals(b)) {
        continue;
      }
      List<String> onlyApi = new ArrayList<>(a);
      onlyApi.removeAll(b);
      List<String> onlySeeded = new ArrayList<>(b);
      onlySeeded.removeAll(a);
      out.add(table + ": " + a.size() + " rows through the API, " + b.size() + " seeded");
      onlyApi.stream().limit(3).forEach(r -> out.add("  only through the API: " + r));
      onlySeeded.stream().limit(3).forEach(r -> out.add("  only seeded:          " + r));
    }
    return out;
  }
}
