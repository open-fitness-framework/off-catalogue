package org.openfitnessframework.off.catalogue.e2e.perf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Everything a run found, filled step by step; the summary is written from it (AC-19). */
final class RunResult {

  String kind = "";
  String machine = "";
  String image = "";
  boolean checksBudgets;
  String started = "";
  long seconds;
  Map<String, String> postgresSettings = new LinkedHashMap<>();
  Map<String, Long> steps = new LinkedHashMap<>();

  RowCheck.@Nullable Result rowCheck;
  Seeder.@Nullable Result seeding;
  AtRest.@Nullable Result atRest;
  List<Measurement.ShapeResult> shapes = new ArrayList<>();
  Measurement.@Nullable ConcurrentResult concurrent;
  PerfEnvironment.@Nullable OfcState afterConcurrent;
  PerfEnvironment.@Nullable Memory idleAfterStart;
  PerfEnvironment.@Nullable Memory idleAfterLoad;
  PlanGate.@Nullable Result plans;

  /** Why the run failed; empty if it passed. */
  List<String> failures = new ArrayList<>();

  /** The step at which the run stopped, if it stopped early. */
  @Nullable String stoppedAt;

  boolean passed() {
    return failures.isEmpty();
  }

  void fail(String reason) {
    failures.add(reason);
  }
}
