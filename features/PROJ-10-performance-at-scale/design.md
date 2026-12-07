# Design: PROJ-10 Performance at Scale

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-e2e (test code, never published)
+-- perf/PerformanceRunIT        the run, started by Maven (profile "performance"): the same code on
|                                GitHub and on a developer machine
+-- perf/Environment             the test environment through the docker command: checks Docker and
|                                the minimum resources (EC-9), builds the image from the working copy
|                                or takes a given image, starts deploy/compose.test.yml with the
|                                overlay deploy/compose.perf.yml, restarts the OFC, reads its RSS and
|                                whether it was killed or restarted
+-- perf/DataSet                 the data set from a fixed seed: definitions, profiles and signed
|                                reports, with the values the measurements draw from
+-- perf/DeterministicKeys       P-256 issuer keys and ES256 signatures derived from the seed at run
|                                time (same seed, same bytes); nothing committed
+-- perf/Seeder                  writes the rows ingest, publication, withdrawal and deletion would
|                                write, in bulk (COPY), several tables in parallel
+-- perf/RowCheck                AC-5: the small data set through the API and `ofc artifact delete`
|                                versus the same documents through the seeder, table by table
+-- perf/Shapes                  every request shape of AC-9 to AC-12 and AC-14 with its budget and
|                                how its values are drawn
+-- perf/Measurement             sequential measurement (warm-up, 500 samples, p50/p95/p99, share of
|                                non-empty answers) and the 16-client phase
+-- perf/PlanGate                reads the plans PostgreSQL logged during the measurements and finds
|                                sequential scans on the catalogue tables
+-- perf/Summary                 summary.md (table) and summary.json

deploy/compose.perf.yml          PostgreSQL with the recommended settings and plan logging (off until
                                 the measurements start); everything else as in compose.test.yml
.github/workflows/performance.yml  manual start on any branch; called by release.yml with the
                                 tested image; summary as workflow summary, JSON kept 90 days
.github/workflows/release.yml    new job "performance" before the approval (not in PR dry runs)
Dockerfile                       JVM settings that give memory back after load (AC-17)
docs/stack.md, docs/operations.md  when the run happens, what it gates, how to start it, the
                                 PostgreSQL settings and the resources the budgets hold under
```

## B) Data Model

Nothing new is stored by the OFC. The run fills the test database with a generated data set:

- **500 definitions** (test kind), each pinned by statements with 20 different parameter values: 10,000 distinct statements, grouped into 100 themes of 100 statements.
- **1,000 profiles**, 50 requirements each, all from one theme; 50 purposes with 20 profiles each. Every tenth profile is withdrawn.
- **1,000 issuers**, one key each; issuer 0 has 20 % of the reports, the others share the rest.
- **20,000 assets** with 5 snapshots each (100,000 snapshots, about 10 reports each, drawn at random) and one extra snapshot with 10,000 reports. An asset belongs to a theme; its reports carry 10 distinct statements of that theme, so that a requirements search with a profile of the same theme finds reports (EC-5).
- **1,000,000 reports** in 1,000,000 slots: every hundredth slot is an equivocating variant of the slot before (same issuer and id, different payload): 990,000 report ids, 1 % of them with a variant. Every tenth slot is withdrawn; 5,000 slots are legally deleted, so only their tombstones remain.
- Storage times increase with the slot, as if the reports had been ingested one after another.

Every document is real: definitions and profiles pass publication, reports are ES256-signed by their issuer's key. Keys and signatures are derived from the seed at run time, so the same seed gives byte-identical documents. Nothing is committed.

Results are written to `off-catalogue-e2e/target/perf/` (`summary.md`, `summary.json`); on GitHub the table becomes the workflow summary and the JSON an artifact kept for 90 days.

## C) Technical Decisions

- **One run, two starters:** the run is test code in `off-catalogue-e2e`, started with Maven. The GitHub workflow only calls the same Maven command and publishes the results; locally it is one command (also with `mvnw.cmd` on Windows), and the run talks to Docker only through the `docker` command, which Docker Desktop provides on every system.
- **Bulk seeding instead of the API:** a million reports through the API would take hours. The seeder computes the rows the OFC stores (with the OFC's own key functions) and writes them with `COPY`. For speed it removes the indexes and constraints of the tables it fills and recreates them afterwards from the database's own definitions, so the schema is exactly what the migrations made (also on a branch with other migrations, EC-8). Then it runs `VACUUM ANALYZE`, as an operated database would have.
- **Proof that the seeded rows are real (AC-5):** before seeding, every run sends a small data set (100 reports of the test issuer, 10 profiles and their definitions) through the API, withdraws a tenth through the API and deletes five reports with `ofc artifact delete` in the container, then reads every table. It empties the tables, seeds the same documents, withdrawals and deletions with the seeder and compares again; only the times the OFC sets when storing are left out. A difference fails the run.
- **Plan gate from the plans PostgreSQL really used:** PostgreSQL's `auto_explain` (part of PostgreSQL) logs the plan of every statement with its parameters, but only from the first warm-up request to the end of the 16-client phase (switched on and off by a configuration reload). Afterwards the run reads the log, keeps one plan per distinct statement and every plan with a sequential scan on a catalogue table, and fails on any such scan, naming the statement and its plan. This needs no list of queries and also catches generic plans of prepared statements. The logging costs a little latency in every measured request; the budgets are therefore checked slightly on the safe side.
- **Measurement:** one client on the runner, over the published port, Java's HTTP client; 50 warm-up and 500 measured requests per shape, values drawn from the data set with a fixed seed. Ingest uses new reports of the test issuer, whose JWKS the warm-up requests put into the cache (EC-7).
- **Budgets (AC-13):** p95 ≤ budget passes, ≤ 2× budget passes as "over budget", above fails. A local run measures the same, but marks every budgeted shape "local (no budget check)" and fails only on plans, errors and memory (AC-3).
- **Memory:** RSS is read from the OFC process (`/proc/1/status`) with `docker exec`, which is not an HTTP request. AC-16 after a fresh start against the seeded database and 60 s without requests; AC-17 2 min after the 16-client phase. Peak memory and "killed or restarted" come from the container state.
- **JVM settings in the image (AC-17):** the G1 collector with a periodic collection when idle and tight free-heap ratios, which together return unused heap to the system, and fewer glibc malloc arenas (local trial: 306 MB idle after load with the old settings, 285 MB with G1 alone, 222 MB with the ratios). Without these, the JVM picks the Serial collector in a 512 MB container and keeps its heap after load. They apply to every use of the image.
- **Release:** `release.yml` calls the performance workflow with the image tested in the "image" job: the OCI archive is loaded into a registry that lives only in the job and pulled by its digest, so exactly the image that will be published is measured. "publish" waits for it; a pull-request dry run skips it.
- **PostgreSQL settings (AC-18):** the overlay starts PostgreSQL with the settings `docs/operations.md` recommends as the minimum for the combined deployment; the run lists them in the summary next to the runner's CPUs and memory.

## D) Dependencies

- No new runtime packages. Test scope only: none beyond what the E2E module already has (PostgreSQL JDBC driver via the core module, Jackson, the core and server test JARs).

## E) Backend Needed?

No new backend. The run measures the existing OFC.

## F) Operations

- **New dependencies → health check:** none
- **New state → `state`:** none (the data set lives only in the throwaway test database)
- **New secrets (names only):** none (keys are derived at run time; test credentials are the recognisable values of the test environment)
- **Feature flag:** none
- **Pipeline:** new workflow `performance.yml`, new job in `release.yml`, `deploy/compose.perf.yml`, JVM settings in the `Dockerfile`; listed in the PR.

## Decision Log
- **Seeding by COPY with rows computed by the run, checked against the API (AC-5)** | **Alternative:** seed through the API, or with `ofc migrate`'s index backfill | **Trade-off:** fast enough for 45 minutes, but the seeder must follow every change of the stored rows; the AC-5 check in every run fails the moment they diverge (2026-12-07)
- **Drop and recreate indexes and constraints around COPY** | **Alternative:** COPY into the indexed tables | **Trade-off:** minutes instead of most of the time budget; the recreated definitions come from the database itself, so nothing can drift (2026-12-07)
- **`auto_explain` during the measurements** | **Alternative:** `pg_stat_statements` plus `EXPLAIN` afterwards | **Trade-off:** the real plans with their parameters (including generic plans), at the cost of some logging overhead in the measured latencies (2026-12-07)
- **Deterministic ECDSA signatures from the seed** | **Alternative:** the JDK's random signatures | **Trade-off:** byte-identical data sets for equal seeds; the derived keys are throwaway test keys, generated at run time (2026-12-07)
- **G1 with periodic collection in the image** | **Alternative:** keep the Serial collector and tune heap ratios | **Trade-off:** slightly higher fixed overhead, but the heap shrinks when idle without any request (2026-12-07)
