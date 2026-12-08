package org.openfitnessframework.off.catalogue.e2e.perf;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The performance run of PROJ-10, step by step: test environment, AC-5 row check, seeding (AC-4),
 * the database brought to rest (AC-21), idle memory after start (AC-16), the sequential
 * measurements (AC-8 to AC-14) and the concurrent phase (AC-15) with the plan log on, the plan gate
 * (AC-6), idle memory after load (AC-17) and the summary (AC-19). Every failure names its step; the
 * summary is written in every case.
 */
final class PerformanceRun {

  /** EC-3: seeding (load, keys, indexes, statistics) must finish within this time. */
  static final Duration SEEDING_LIMIT = Duration.ofMinutes(25);

  static final Duration IDLE_AFTER_START = Duration.ofSeconds(60);
  static final Duration IDLE_AFTER_LOAD = Duration.ofMinutes(2);
  static final Duration CONCURRENT = Duration.ofMinutes(2);
  static final int CLIENTS = 16;

  /** Cursors collected for the "page with cursor" shape. */
  static final int CURSORS = 50;

  /** The PostgreSQL settings the summary lists (AC-18). */
  static final List<String> POSTGRES_SETTINGS =
      List.of(
          "server_version",
          "shared_buffers",
          "effective_cache_size",
          "work_mem",
          "maintenance_work_mem",
          "random_page_cost",
          "effective_io_concurrency",
          "max_connections");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final PerfEnvironment env;
  private final PerfConfig config;
  private final Path out;
  private final RunResult r = new RunResult();
  private String step = "environment";
  private Instant stepStarted = Instant.now();

  PerformanceRun(PerfEnvironment env, PerfConfig config, Path out) {
    this.env = Objects.requireNonNull(env, "env");
    this.config = Objects.requireNonNull(config, "config");
    this.out = Objects.requireNonNull(out, "out");
  }

  private void step(String name) {
    r.steps.put(step, Progress.seconds(stepStarted));
    step = name;
    stepStarted = Instant.now();
    Progress.log(name, "started");
  }

  RunResult run() {
    Instant started = Instant.now();
    r.started = started.truncatedTo(ChronoUnit.SECONDS).toString();
    r.checksBudgets = env.checksBudgets();
    r.kind = env.kind();
    RunServers servers = null;
    try {
      Progress.log(step, "started");
      env.start();
      r.machine = env.machine();
      r.image = env.image();
      Database db = env.database();
      for (String setting : POSTGRES_SETTINGS) {
        r.postgresSettings.put(setting, db.query("SHOW " + setting).get(0).get(0));
      }
      servers = new RunServers(env.tlsDir());
      Measurement http = new Measurement(env.baseUrl());

      step("AC-5 row check");
      RowCheck.Result row =
          RowCheck.run(env, servers, http, Instant.now().plus(Duration.ofMinutes(5)));
      r.rowCheck = row;
      if (!row.equal()) {
        r.fail("AC-5: the seeded rows differ from the rows the OFC stores (see the differences)");
      }

      step("seeding");
      DataSet data = new DataSet(config, DataSet::seededIssuer);
      Seeder seeder = new Seeder(db, data, Math.max(2, Runtime.getRuntime().availableProcessors()));
      try {
        r.seeding = seeder.seed(Instant.now().plus(SEEDING_LIMIT));
      } catch (Exception e) {
        throw new PerfFailure(
            "seeding",
            "seeding failed or did not finish within "
                + SEEDING_LIMIT.toMinutes()
                + " min: "
                + rootMessage(e),
            e);
      }

      step(AtRest.STEP);
      try {
        r.atRest =
            AtRest.bring(
                db,
                Seeder.schema(db).tables(),
                Math.max(2, Runtime.getRuntime().availableProcessors()),
                Instant.now().plus(AtRest.LIMIT));
      } catch (PerfFailure f) {
        throw f;
      } catch (Exception e) {
        throw new PerfFailure(
            AtRest.STEP,
            "the database was not at rest within "
                + AtRest.LIMIT.toMinutes()
                + " min: "
                + rootMessage(e),
            e);
      }

      step("AC-16 idle after start");
      env.restartOfc();
      Thread.sleep(IDLE_AFTER_START.toMillis());
      PerfEnvironment.Memory atStart = env.ofcMemory();
      r.idleAfterStart = atStart;
      if (atStart.rssKb() > Summary.RSS_LIMIT_KB) {
        r.fail("AC-16: RSS " + atStart.rssKb() / 1024 + " MB after start, more than 256 MB");
      }

      step("measurements");
      PlanGate gate = new PlanGate(db);
      gate.logging(true);
      TestReports.IssuerKey testKey =
          PerfKeys.issuerKey(config.seed(), "test-issuer", servers.issuerUri() + "/key-1");
      servers.serveIssuerJwks(TestReports.jwksOf(testKey));
      RunServers s = servers;
      Shapes.Context ctx =
          new Shapes.Context(
              data,
              seeder,
              servers.issuerUri(),
              testKey,
              s::publishToken,
              cursors(http),
              new AtomicInteger());
      List<Shape> shapes = Shapes.all(ctx);
      for (Shape shape : shapes) {
        Measurement.ShapeResult result = http.measure(shape, env.checksBudgets());
        r.shapes.add(result);
        Progress.log(
            step,
            String.format(
                java.util.Locale.ROOT,
                "%s: p50 %.1f, p95 %.1f, p99 %.1f ms, %s",
                shape.name(),
                result.p50(),
                result.p95(),
                result.p99(),
                result.state().label
                    + (result.problem() == null ? "" : " (" + result.problem() + ")")));
        if (result.state() == Measurement.State.FAILED) {
          r.fail(
              shape.criterion()
                  + ": "
                  + shape.name()
                  + " "
                  + (result.problem() != null
                      ? result.problem()
                      : String.format(
                          java.util.Locale.ROOT,
                          "p95 %.1f ms is more than twice the budget of %d ms",
                          result.p95(),
                          shape.budgetMs())));
        }
      }

      step("AC-15 concurrent phase");
      PerfEnvironment.OfcState before = env.ofcState();
      Measurement.ConcurrentResult concurrent = http.concurrent(shapes, CLIENTS, CONCURRENT);
      r.concurrent = concurrent;
      PerfEnvironment.OfcState after = env.ofcState();
      r.afterConcurrent = after;
      gate.logging(false);
      if (!after.running() || after.oomKilled() || !after.startedAt().equals(before.startedAt())) {
        throw new PerfFailure(
            "AC-15 concurrent phase",
            "the OFC container was "
                + (after.oomKilled()
                    ? "killed for lack of memory (OOMKilled)"
                    : "stopped or restarted")
                + " during the concurrent phase (running "
                + after.running()
                + ", exit code "
                + after.exitCode()
                + ")");
      }
      if (concurrent.serverErrors() > 0 || concurrent.failedRequests() > 0) {
        r.fail(
            "AC-15: "
                + concurrent.serverErrors()
                + " answers 5xx and "
                + concurrent.failedRequests()
                + " requests without answer in the concurrent phase: "
                + concurrent.examples());
      }

      step("AC-6 plan gate and AC-17 idle after load");
      Instant idleFrom = Instant.now();
      PlanGate.Result plans = gate.check(env);
      r.plans = plans;
      if (plans.plans() == 0) {
        r.fail("AC-6: no plan was logged; the plan gate could not check anything");
      }
      if (!plans.violations().isEmpty()) {
        r.fail(
            "AC-6: "
                + plans.violations().size()
                + " statements read a catalogue table with a sequential scan (plans below)");
      }
      long left = IDLE_AFTER_LOAD.toMillis() - Duration.between(idleFrom, Instant.now()).toMillis();
      if (left > 0) {
        Thread.sleep(left);
      }
      PerfEnvironment.Memory afterLoad = env.ofcMemory();
      r.idleAfterLoad = afterLoad;
      if (afterLoad.rssKb() > Summary.RSS_LIMIT_KB) {
        r.fail("AC-17: RSS " + afterLoad.rssKb() / 1024 + " MB 2 min after load, more than 256 MB");
      }
      r.steps.put(step, Progress.seconds(stepStarted));
    } catch (PerfFailure f) {
      r.stoppedAt = f.step();
      r.fail(f.step() + ": " + f.getMessage());
      r.steps.put(step, Progress.seconds(stepStarted));
      logs();
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      r.stoppedAt = step;
      r.fail(step + ": " + rootMessage(e));
      r.steps.put(step, Progress.seconds(stepStarted));
      e.printStackTrace(System.out);
      logs();
    } finally {
      r.seconds = Progress.seconds(started);
      try {
        Summary.write(r, out);
        Progress.log("summary", "written to " + out.resolve("summary.md"));
      } catch (java.io.IOException e) {
        Progress.log("summary", "could not be written: " + e.getMessage());
      }
      if (servers != null) {
        servers.close();
      }
      try {
        env.stop();
      } catch (java.io.IOException e) {
        Progress.log("environment", "could not be stopped: " + e.getMessage());
      }
    }
    return r;
  }

  private void logs() {
    if (env instanceof DockerEnvironment docker) {
      Progress.log("environment", "last log lines of the OFC and PostgreSQL:\n" + docker.logs());
    }
  }

  private static String rootMessage(Throwable e) {
    Throwable t = e;
    StringBuilder message = new StringBuilder(String.valueOf(t.getMessage()));
    for (int depth = 0; t.getCause() != null && depth < 10; depth++) {
      t = java.util.Objects.requireNonNull(t.getCause());
      message.append(" ← ").append(t.getMessage());
    }
    return message.toString();
  }

  /** Cursors of the unfiltered report list, page after page (the "page with cursor" shape). */
  private static List<String> cursors(Measurement http) throws Exception {
    List<String> cursors = new ArrayList<>();
    String path = "/v1/reports";
    while (cursors.size() < CURSORS) {
      Measurement.Response response = http.send(Shape.Request.get(path));
      if (response.status() != 200) {
        throw new PerfFailure("measurements", "GET " + path + " answered " + response.status());
      }
      JsonNode next = JSON.readTree(response.body()).path("next");
      if (!next.isString()) {
        break;
      }
      String url = next.asString();
      String cursor =
          URLDecoder.decode(url.substring(url.indexOf("cursor=") + 7), StandardCharsets.UTF_8);
      cursors.add(cursor);
      path = "/v1/reports?cursor=" + Shapes.enc(cursor);
    }
    if (cursors.isEmpty()) {
      throw new PerfFailure("measurements", "the report list has no second page");
    }
    return cursors;
  }
}
