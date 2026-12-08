package org.openfitnessframework.off.catalogue.e2e.perf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The summary of a run (AC-19): one table with every shape, the memory values, the concurrent phase
 * and every failed plan, as Markdown ({@code summary.md}, the workflow summary on GitHub) and the
 * same results as JSON ({@code summary.json}).
 */
final class Summary {

  static final int RSS_LIMIT_KB = 256 * 1024;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Summary() {}

  private static String ms(double value) {
    return Double.isNaN(value) ? "–" : String.format(Locale.ROOT, "%.1f", value);
  }

  private static String mb(long kb) {
    return String.format(Locale.ROOT, "%.0f MB", kb / 1024.0);
  }

  static String markdown(RunResult r) {
    StringBuilder md = new StringBuilder();
    md.append("## Performance at scale (PROJ-10): ")
        .append(r.passed() ? "✅ passed" : "❌ failed")
        .append("\n\n");
    if (!r.checksBudgets) {
      md.append("> **Local run** on ")
          .append(r.machine)
          .append(
              ". Its latencies are **not** the budget check of the PRD: only a run on a"
                  + " GitHub-hosted runner checks them. Plans, errors and memory are checked with the"
                  + " same rules.\n\n");
    }
    md.append("| | |\n|---|---|\n");
    md.append("| Where | ").append(r.kind).append(" |\n");
    md.append("| Machine | ").append(r.machine).append(" |\n");
    md.append("| Image | `").append(r.image).append("` |\n");
    md.append("| Started | ").append(r.started).append(" |\n");
    md.append("| Duration | ")
        .append(r.seconds / 60)
        .append(" min ")
        .append(r.seconds % 60)
        .append(" s |\n");
    StringBuilder settings = new StringBuilder();
    r.postgresSettings.forEach(
        (k, v) -> settings.append('`').append(k).append(" = ").append(v).append("` "));
    md.append("| PostgreSQL | ").append(settings.toString().strip()).append(" |\n");
    StringBuilder steps = new StringBuilder();
    r.steps.forEach((k, v) -> steps.append(k).append(" ").append(v).append(" s · "));
    md.append("| Steps | ")
        .append(steps.length() > 3 ? steps.substring(0, steps.length() - 3) : "")
        .append(" |\n\n");

    if (!r.failures.isEmpty()) {
      md.append("### Failures\n\n");
      for (String f : r.failures) {
        md.append("- ").append(f).append('\n');
      }
      md.append('\n');
    }

    md.append("### Latencies (AC-8 to AC-14)\n\n");
    md.append("Sequential, one client, ")
        .append(Measurement.WARMUPS)
        .append(" warm-up and ")
        .append(Measurement.SAMPLES)
        .append(
            " measured requests per shape; times in ms. Budgets apply to p95: at most the"
                + " budget passes, up to twice the budget passes as over budget, above fails.\n\n");
    md.append("| Shape | Criterion | Samples | p50 | p95 | p99 | Budget | Non-empty | State |\n");
    md.append("|---|---|---:|---:|---:|---:|---:|---:|---|\n");
    for (Measurement.ShapeResult s : r.shapes) {
      Integer budget = s.shape().budgetMs();
      md.append("| ")
          .append(s.shape().name())
          .append(" | ")
          .append(s.shape().criterion())
          .append(" | ")
          .append(s.samples())
          .append(" | ")
          .append(ms(s.p50()))
          .append(" | ")
          .append(ms(s.p95()))
          .append(" | ")
          .append(ms(s.p99()))
          .append(" | ")
          .append(budget == null ? "–" : budget + " ms")
          .append(" | ")
          .append(
              s.shape().search()
                  ? String.format(Locale.ROOT, "%.0f %%", s.nonEmptyShare() * 100)
                  : "–")
          .append(" | ")
          .append(icon(s.state()))
          .append(' ')
          .append(s.state().label);
      String problem = s.problem();
      if (problem != null) {
        md.append(": ").append(problem.replace("|", "\\|").replace("\n", " "));
      }
      md.append(" |\n");
    }
    md.append('\n');

    md.append("### Memory (AC-15 to AC-17)\n\n");
    md.append("| Check | Value | Limit | Result |\n|---|---:|---:|---|\n");
    memoryRow(md, "RSS 60 s after start, idle (AC-16)", r.idleAfterStart);
    memoryRow(md, "RSS 2 min after the concurrent phase, idle (AC-17)", r.idleAfterLoad);
    PerfEnvironment.OfcState state = r.afterConcurrent;
    if (state != null) {
      md.append("| Container after the concurrent phase (AC-15) | ")
          .append(state.running() ? "running" : "not running (exit " + state.exitCode() + ")")
          .append(state.oomKilled() ? ", killed for lack of memory" : "")
          .append(state.peakMemoryBytes() > 0 ? ", peak " + mb(state.peakMemoryBytes() / 1024) : "")
          .append(" | 512 MB | ")
          .append(state.running() && !state.oomKilled() ? "✅" : "❌")
          .append(" |\n");
    }
    md.append('\n');

    Measurement.ConcurrentResult c = r.concurrent;
    if (c != null) {
      md.append("### Concurrent phase (AC-15)\n\n");
      md.append(c.clients())
          .append(" clients for ")
          .append(c.duration().toMinutes())
          .append(" min: ")
          .append(c.requests())
          .append(" requests, ")
          .append(String.format(Locale.ROOT, "%.0f", c.requestsPerSecond()))
          .append(" requests/s, p95 ")
          .append(ms(c.p95()))
          .append(" ms (no budget). Statuses: ")
          .append(c.statuses())
          .append(". ")
          .append(
              c.serverErrors() == 0 && c.failedRequests() == 0
                  ? "✅ no 5xx, no failed request."
                  : "❌ "
                      + c.serverErrors()
                      + " answers 5xx, "
                      + c.failedRequests()
                      + " requests without answer: "
                      + c.examples())
          .append("\n\n");
    }

    PlanGate.Result plans = r.plans;
    if (plans != null) {
      md.append("### Query plans (AC-6, hard gate)\n\n");
      md.append(plans.plans())
          .append(" plans of ")
          .append(plans.statements())
          .append(" distinct statements logged during AC-8 to AC-15. ");
      if (plans.plans() == 0) {
        md.append("❌ No plan was logged, so nothing was checked.\n\n");
      } else if (plans.violations().isEmpty()) {
        md.append("✅ None reads a catalogue table with a sequential scan.\n\n");
      } else {
        md.append("❌ ")
            .append(plans.violations().size())
            .append(" statements read a catalogue table with a sequential scan:\n\n");
        for (PlanGate.Violation v : plans.violations()) {
          md.append("<details><summary>Seq Scan on ")
              .append(String.join(", ", v.tables()))
              .append(": <code>")
              .append(escape(abbreviate(v.statement(), 160)))
              .append("</code></summary>\n\n```sql\n")
              .append(v.statement())
              .append("\n```\n\nParameters: `")
              .append(v.parameters())
              .append("`\n\n```json\n")
              .append(v.plan())
              .append("\n```\n\n</details>\n\n");
        }
      }
    }

    RowCheck.Result row = r.rowCheck;
    if (row != null) {
      md.append("### Seeded rows equal stored rows (AC-5)\n\n");
      md.append(row.definitions())
          .append(" definitions, ")
          .append(row.profiles())
          .append(" profiles and ")
          .append(row.reports())
          .append(" reports through the API, ")
          .append(row.withdrawn())
          .append(" withdrawn through the API, ")
          .append(row.deleted())
          .append(" deleted with `ofc artifact delete`: ")
          .append(row.rows())
          .append(" rows in ")
          .append(row.tables())
          .append(" tables. ")
          .append(row.equal() ? "✅ The seeder writes the same rows." : "❌ Differences:")
          .append('\n');
      if (!row.equal()) {
        md.append("\n```\n");
        row.differences().forEach(d -> md.append(d).append('\n'));
        md.append("```\n");
      }
      md.append('\n');
    }
    Seeder.Result seeding = r.seeding;
    if (seeding != null) {
      md.append("### Data set (AC-4)\n\n");
      md.append("Seed ")
          .append(PerfConfig.SEED)
          .append(", written in ")
          .append(seeding.load().toSeconds())
          .append(" s, keys, indexes and statistics in ")
          .append(seeding.rebuild().toSeconds())
          .append(" s. Rows: ");
      StringBuilder rows = new StringBuilder();
      for (Map.Entry<String, Long> e : seeding.rows().entrySet()) {
        rows.append('`').append(e.getKey()).append("` ").append(e.getValue()).append(", ");
      }
      md.append(rows.length() > 2 ? rows.substring(0, rows.length() - 2) : "").append(".\n");
    }
    AtRest.Result atRest = r.atRest;
    if (atRest != null) {
      md.append("\n### Database at rest before the measurements (AC-21)\n\n");
      md.append(
          String.format(
              java.util.Locale.ROOT,
              "%d tables vacuumed and analysed in %d s, no autovacuum worker after %d s,"
                  + " checkpoint in %d s, %d tables, TOAST tables and indexes (%.1f GB) read"
                  + " into memory in %d s. Machine: %s.%n",
              atRest.tables(),
              atRest.vacuum().toSeconds(),
              atRest.autovacuumWait().toSeconds(),
              atRest.checkpoint().toSeconds(),
              atRest.relations(),
              atRest.bytes() / 1e9,
              atRest.prewarm().toSeconds(),
              r.machine));
    }
    return md.toString();
  }

  private static String icon(Measurement.State state) {
    return switch (state) {
      case PASSED -> "✅";
      case OVER_BUDGET -> "⚠️";
      case FAILED -> "❌";
      case MEASURED, LOCAL -> "ℹ️";
    };
  }

  private static void memoryRow(
      StringBuilder md, String name, PerfEnvironment.@Nullable Memory memory) {
    if (memory == null) {
      return;
    }
    md.append("| ")
        .append(name)
        .append(" | ")
        .append(mb(memory.rssKb()))
        .append(" | 256 MB | ")
        .append(memory.rssKb() <= RSS_LIMIT_KB ? "✅" : "❌")
        .append(" |\n");
  }

  private static String abbreviate(String text, int max) {
    String flat = text.replaceAll("\\s+", " ");
    return flat.length() <= max ? flat : flat.substring(0, max) + "…";
  }

  private static String escape(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  static String json(RunResult r) {
    ObjectNode root = JSON.createObjectNode();
    root.put("passed", r.passed());
    root.put("where", r.kind);
    root.put("machine", r.machine);
    root.put("image", r.image);
    root.put("budgetsChecked", r.checksBudgets);
    root.put("started", r.started);
    root.put("seconds", r.seconds);
    if (r.stoppedAt != null) {
      root.put("stoppedAt", r.stoppedAt);
    }
    ArrayNode failures = root.putArray("failures");
    r.failures.forEach(failures::add);
    ObjectNode pg = root.putObject("postgresSettings");
    r.postgresSettings.forEach(pg::put);
    ObjectNode steps = root.putObject("stepSeconds");
    r.steps.forEach(steps::put);
    ArrayNode shapes = root.putArray("shapes");
    for (Measurement.ShapeResult s : r.shapes) {
      ObjectNode n = shapes.addObject();
      n.put("name", s.shape().name());
      n.put("criterion", s.shape().criterion());
      n.put("samples", s.samples());
      n.put("p50Ms", round(s.p50()));
      n.put("p95Ms", round(s.p95()));
      n.put("p99Ms", round(s.p99()));
      Integer budget = s.shape().budgetMs();
      if (budget == null) {
        n.putNull("budgetMs");
      } else {
        n.put("budgetMs", budget);
      }
      if (s.shape().search()) {
        n.put("nonEmptyShare", round(s.nonEmptyShare()));
      }
      n.put("state", s.state().label);
      String problem = s.problem();
      if (problem != null) {
        n.put("problem", problem);
      }
    }
    ObjectNode memory = root.putObject("memory");
    memory.put("rssLimitKb", RSS_LIMIT_KB);
    PerfEnvironment.Memory start = r.idleAfterStart;
    if (start != null) {
      memory.put("idleAfterStartRssKb", start.rssKb());
    }
    PerfEnvironment.Memory load = r.idleAfterLoad;
    if (load != null) {
      memory.put("idleAfterLoadRssKb", load.rssKb());
      memory.put("peakRssKb", load.peakRssKb());
    }
    PerfEnvironment.OfcState state = r.afterConcurrent;
    if (state != null) {
      ObjectNode s = root.putObject("containerAfterConcurrentPhase");
      s.put("running", state.running());
      s.put("oomKilled", state.oomKilled());
      s.put("startedAt", state.startedAt());
      s.put("peakMemoryBytes", state.peakMemoryBytes());
    }
    Measurement.ConcurrentResult c = r.concurrent;
    if (c != null) {
      ObjectNode n = root.putObject("concurrent");
      n.put("clients", c.clients());
      n.put("seconds", c.duration().toSeconds());
      n.put("requests", c.requests());
      n.put("requestsPerSecond", round(c.requestsPerSecond()));
      n.put("p95Ms", round(c.p95()));
      ObjectNode statuses = n.putObject("statuses");
      c.statuses().forEach(statuses::put);
      n.put("serverErrors", c.serverErrors());
      n.put("requestsWithoutAnswer", c.failedRequests());
    }
    PlanGate.Result plans = r.plans;
    if (plans != null) {
      ObjectNode n = root.putObject("plans");
      n.put("logged", plans.plans());
      n.put("distinctStatements", plans.statements());
      ArrayNode tables = n.putArray("gatedTables");
      plans.gatedTables().forEach(tables::add);
      ArrayNode violations = n.putArray("sequentialScans");
      for (PlanGate.Violation v : plans.violations()) {
        ObjectNode o = violations.addObject();
        o.put("statement", v.statement());
        ArrayNode t = o.putArray("tables");
        v.tables().forEach(t::add);
        o.put("parameters", v.parameters());
        o.put("plan", v.plan());
      }
    }
    RowCheck.Result row = r.rowCheck;
    if (row != null) {
      ObjectNode n = root.putObject("rowCheck");
      n.put("equal", row.equal());
      n.put("tables", row.tables());
      n.put("rows", row.rows());
      ArrayNode d = n.putArray("differences");
      row.differences().forEach(d::add);
    }
    Seeder.Result seeding = r.seeding;
    if (seeding != null) {
      ObjectNode n = root.putObject("dataSet");
      n.put("seed", PerfConfig.SEED);
      n.put("loadSeconds", seeding.load().toSeconds());
      n.put("rebuildSeconds", seeding.rebuild().toSeconds());
      ObjectNode rows = n.putObject("rows");
      seeding.rows().forEach(rows::put);
    }
    AtRest.Result atRest = r.atRest;
    if (atRest != null) {
      ObjectNode n = root.putObject("atRest");
      n.put("tables", atRest.tables());
      n.put("vacuumSeconds", atRest.vacuum().toSeconds());
      n.put("autovacuumWaitSeconds", atRest.autovacuumWait().toSeconds());
      n.put("checkpointSeconds", atRest.checkpoint().toSeconds());
      n.put("relationsRead", atRest.relations());
      n.put("bytesRead", atRest.bytes());
      n.put("readSeconds", atRest.prewarm().toSeconds());
    }
    return root.toPrettyString();
  }

  private static double round(double value) {
    return Double.isNaN(value) ? -1 : Math.round(value * 100) / 100.0;
  }

  static void write(RunResult r, Path dir) throws IOException {
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("summary.md"), markdown(r), StandardCharsets.UTF_8);
    Files.writeString(dir.resolve("summary.json"), json(r), StandardCharsets.UTF_8);
  }
}
