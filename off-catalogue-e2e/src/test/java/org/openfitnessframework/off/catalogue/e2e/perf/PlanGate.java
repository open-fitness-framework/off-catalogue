package org.openfitnessframework.off.catalogue.e2e.perf;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The plan gate (AC-6): PostgreSQL's {@code auto_explain} logs the plan of every statement the OFC
 * runs, with its parameters, from the first warm-up request to the end of the concurrent phase. The
 * gate reads the log afterwards and finds every statement with a sequential scan on a catalogue
 * table. Statements of the run's own connections are not counted.
 */
final class PlanGate {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PLAN_MARKER = "plan:\n";

  private final Database db;

  PlanGate(Database db) {
    this.db = Objects.requireNonNull(db, "db");
  }

  /**
   * Switches the logging of every plan on or off (a configuration reload, no restart) and checks
   * that the setting took effect: a value given on PostgreSQL's command line would override it.
   */
  void logging(boolean on) throws SQLException, PerfFailure {
    String value = on ? "0" : "-1";
    db.execute("ALTER SYSTEM SET auto_explain.log_min_duration = " + value);
    db.query("SELECT pg_reload_conf()");
    try {
      // The backends read the new configuration before their next statement
      Thread.sleep(1_000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    List<List<String>> rows =
        db.query(
            "SELECT setting, source FROM pg_settings"
                + " WHERE name = 'auto_explain.log_min_duration'");
    if (on && (rows.isEmpty() || !value.equals(rows.get(0).get(0)))) {
      throw new PerfFailure(
          "AC-6 plan gate",
          "plan logging could not be switched on (auto_explain.log_min_duration: "
              + (rows.isEmpty() ? "auto_explain not loaded" : rows.get(0))
              + "); session_preload_libraries must load auto_explain and nothing may set"
              + " auto_explain.log_min_duration on the command line");
    }
  }

  /** A statement that read a gated table sequentially. */
  record Violation(String statement, Set<String> tables, String parameters, String plan) {}

  /** What the gate found. */
  record Result(long plans, int statements, List<Violation> violations, Set<String> gatedTables) {}

  /** The statements seen so far, keyed by their text. */
  static final class Seen {
    long plans;
    final Map<String, @Nullable Violation> statements = new LinkedHashMap<>();
  }

  /**
   * Reads the log of the measurements.
   *
   * @param environment the test environment
   * @return the distinct statements and the violations
   * @throws Exception if the log cannot be read
   */
  Result check(PerfEnvironment environment) throws Exception {
    Set<String> gated = new LinkedHashSet<>();
    for (List<String> row :
        db.query(
            "SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename <> '"
                + Seeder.FLYWAY
                + "' ORDER BY 1")) {
      gated.add(row.get(0));
    }
    Seen seen = new Seen();
    environment.readDatabaseLog(line -> read(line, gated, seen));
    List<Violation> violations = new ArrayList<>();
    for (Violation v : seen.statements.values()) {
      if (v != null) {
        violations.add(v);
      }
    }
    return new Result(seen.plans, seen.statements.size(), violations, gated);
  }

  /** One line of the JSON log. */
  static void read(String line, Set<String> gated, Seen seen) {
    if (!line.contains("Query Text")) {
      return;
    }
    JsonNode entry;
    try {
      entry = JSON.readTree(line);
    } catch (RuntimeException e) {
      return;
    }
    if (Database.APPLICATION_NAME.equals(entry.path("application_name").asString(""))) {
      return;
    }
    String message = entry.path("message").asString("");
    int at = message.indexOf(PLAN_MARKER);
    if (at < 0) {
      return;
    }
    String planText = message.substring(at + PLAN_MARKER.length());
    String text = queryText(planText);
    if (text == null) {
      return;
    }
    seen.plans++;
    boolean known = seen.statements.containsKey(text);
    if (known && (seen.statements.get(text) != null || !planText.contains("\"Seq Scan\""))) {
      return;
    }
    JsonNode plan = JSON.readTree(planText);
    Set<String> tables = new LinkedHashSet<>();
    sequentialScans(plan.path("Plan"), gated, tables);
    Violation violation = null;
    if (!tables.isEmpty()) {
      violation =
          new Violation(
              text, tables, plan.path("Query Parameters").asString(""), plan.toPrettyString());
    }
    seen.statements.put(text, violation);
  }

  /** The query text of an auto_explain plan in JSON, without parsing the whole plan. */
  static @Nullable String queryText(String planText) {
    int key = planText.indexOf("\"Query Text\":");
    if (key < 0) {
      return null;
    }
    int end = planText.indexOf('\n', key);
    String value =
        planText
            .substring(key + "\"Query Text\":".length(), end < 0 ? planText.length() : end)
            .trim();
    if (value.endsWith(",")) {
      value = value.substring(0, value.length() - 1);
    }
    try {
      return JSON.readTree(value).asString();
    } catch (RuntimeException e) {
      return value;
    }
  }

  static void sequentialScans(JsonNode node, Set<String> gated, Set<String> found) {
    if (node.isMissingNode() || node.isNull()) {
      return;
    }
    if ("Seq Scan".equals(node.path("Node Type").asString(""))) {
      String relation = node.path("Relation Name").asString("");
      if (gated.contains(relation)) {
        found.add(relation);
      }
    }
    for (JsonNode child : node.path("Plans")) {
      sequentialScans(child, gated, found);
    }
  }
}
