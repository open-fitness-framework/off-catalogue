# QA Report: PROJ-10 Performance at Scale (#59)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** `8d53b27` (the 1M run on a GitHub-hosted runner, run 47851596487, and locally; the branch was then rebased onto `main`, which brought only PROJ-11's examples and no schema change, and `./mvnw -B verify` ran again)

## Result
**Production-ready:** Yes. The full run at 1 million reports passed on a standard GitHub-hosted runner in 20 min 17 s (limit 45 min). Its release path (the tested image handed over by `release.yml`) can only run in a release or a manually started release dry run after the merge and is checked here by reading and `actionlint` only (see AC-2).
- Acceptance criteria: 20 of 20 addressed; 19 shown in a run or locally, AC-2 by review only (⏳ first manual release dry run)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

How it was tested:
- **GitHub-hosted runner (`ubuntu-latest`, 4 CPUs, 16 GB):** the workflow `performance` ran on this branch through a temporary `push` trigger (added and removed again in this PR; a manual start needs the workflow on `main`). First trial (run 47846590051): everything passed except the plan gate, which had logged no plan (bug B-1 below, fixed). Second trial (run 47851596487) after the fix: passed (environment 75 s, AC-5 14 s, seeding 598 s, measurements 221 s, concurrent phase 121 s, idle checks 186 s).
- **Locally (no Docker daemon in the factory container):** the same run against a local PostgreSQL 19 with the run's settings and the OFC JAR limited to 512 MB (`-XX:MaxRAM=512m`), with 20,000 slots instead of 1,000,000: AC-5 row check, seeding, all shapes, concurrent phase, plan gate (265,512 plans of 54 statements, no sequential scan) and the memory checks passed. The Maven command `./mvnw -B -Pperformance -pl off-catalogue-e2e -am -DskipTests verify` without Docker stops at once with "Docker is not available: start Docker …" and writes a summary (EC-9).
- **Build:** `./mvnw -B verify` green (290 server tests, `DataSetTest` with 6 tests of the generator: off-core's report verifier accepts the generated reports, same seed same bytes, JCS form, variant, proportions, active profiles per theme).

## Acceptance Criteria
- ✅ AC-1: manual start on a branch builds the image from the branch (`off-catalogue:perf-local`), starts `compose.test.yml` + `compose.perf.yml` with the OFC at 512 MB, seeds, runs AC-5 to AC-17; 20 min 17 s on the GitHub-hosted runner.
- ⏳ AC-2: `release.yml` job `performance` (needs `prepare`, `image`; `if: github.event_name != 'pull_request'`) calls `performance.yml` with the image artifact and its digest; the archive is checked against the digest, loaded into a registry inside the job and pulled by digest; `publish` needs `performance`. The PR's release dry run skips it, as intended. The first manual release dry run after the merge will show it.
- ✅ AC-3: local command documented (operations runbook "Performance run", stack.md); builds the image from the working copy; summary marked "local, budget not checked" with CPUs and memory (seen in the local trial).
- ✅ AC-4: 1,000,000 report slots from seed 20261207: 995,000 reports stored + 5,000 tombstones, 9,950,000 statement rows, 1 % variants, 1,000 issuers (issuer 0 with 20 %), 100,000 snapshots of 20,000 assets plus a 10,000-report snapshot, 500 definitions, 1,000 profiles × 50 requirements, 100,100 withdrawals (a tenth of reports and profiles). Keys and signatures derived from the seed at run time; nothing committed.
- ✅ AC-5: 100 reports, 10 profiles and 50 definitions through the API, 11 withdrawn through the API, 5 deleted with `ofc artifact delete`: 2,552 rows in 16 tables equal to the seeder's rows (GitHub and locally).
- ✅ AC-6: `auto_explain` logs every plan with its parameters from the first warm-up to the end of the concurrent phase; at 1M: 233,242 plans of 54 distinct statements, none with a sequential scan on a catalogue table. The run now also checks that logging really is on (bug B-1).
- ✅ AC-7: only statements that ran are gated; the per-feature `EXPLAIN` tests stay unchanged.
- ✅ AC-8: one sequential client, 50 warm-ups, 500 samples, values drawn from the data set; p50/p95/p99 per shape.
- ✅ AC-9: snapshot-binding p95 at 1M: `snapshotId` 20.9 ms, `assetId` 41.0 ms, `representationId` 20.8 ms, `digest` + `digestKind` 11.5 ms, 10,000-report snapshot 15.4 ms (budget 50 ms).
- ✅ AC-10: requirements p95: `GET` profile + `snapshotId` 12.8 ms (10,000-report snapshot 21.1 ms), `POST /v1/reports/search` with 50 statements 13.4 ms (20.6 ms) (budget 200 ms).
- ✅ AC-11: pinned retrieval p95: report 3.5 ms, profile 2.8 ms, definition 2.0 ms (budget 20 ms).
- ✅ AC-12: ingest p95 28.4 ms (budget 200 ms), test issuer JWKS on HTTPS in the run, cached by the warm-ups.
- ✅ AC-13: passed / over budget / failed by p95 against 1× and 2× the budget, only on GitHub-hosted runners (`RUNNER_ENVIRONMENT=github-hosted`).
- ✅ AC-14: 22 unbudgeted shapes measured and shown, including `withdrawn=include` variants and the deleted digest (`410`).
- ✅ AC-15: 16 clients, 2 min: 35,453 requests (295 per second), p95 118.4 ms, no `5xx`, no request without answer; container running, not restarted, peak 274 MB of 512 MB.
- ✅ AC-16: RSS 60 s after start: 138 MB (≤ 256 MB).
- ✅ AC-17: RSS 2 min after load: 214 MB (≤ 256 MB). Needed new image settings (G1, periodic collection every 30 s, `MinHeapFreeRatio=10`, `MaxHeapFreeRatio=30`, `MALLOC_ARENA_MAX=2`); local trial: 306 MB with the old settings, 285 MB with G1 alone, 222 MB with all of them.
- ✅ AC-18: PostgreSQL in the run uses the settings of `docs/operations.md` (section 1, "PostgreSQL settings"), printed in every summary; the runner's resources are named there as the budgets' conditions.
- ✅ AC-19: summary table (shape, criterion, samples, p50, p95, p99, budget, non-empty share, state), memory, concurrent phase, plan gate with every violation and plan; `summary.json` with the same; workflow summary and artifact `performance-<run>-<attempt>` kept 90 days.
- ✅ AC-20: `docs/stack.md` (testing) and `docs/operations.md` (runbook "Performance run") say when it runs, what it gates, how to start it on a branch and locally with the minimum resources (4 CPUs, 8 GB memory, 40 GB free disk); stack.md no longer calls it a CI job of every build.

## Edge Cases
- ✅ EC-1: 1×–2× is "over budget" and passes (judging code; no shape came near its budget at 1M).
- ✅ EC-2: any `Seq Scan` on a catalogue table in a logged plan fails the run with the statement, parameters and plan; seen in local trials while building (statements of the run's own connections excluded by `application_name`).
- ✅ EC-3: seeding has a 25-minute limit (statement timeout to the deadline), failure names the step; at 1M it took about 10 minutes.
- ✅ EC-4: container state before and after the concurrent phase (running, OOMKilled, start time); a kill fails the run naming the phase and the reason.
- ✅ EC-5: every search shape returned items in 100 % of its requests at 1M (minimum 90 %).
- ✅ EC-6: the 10,000-report snapshot is measured by its first page only.
- ✅ EC-7: the warm-ups of the ingest shape fetch and cache the test issuer's JWKS.
- ✅ EC-8: the seeder reads the tables, keys and indexes of the migrated schema and recreates them from the database's own definitions; AC-5 fails if the stored rows change.
- ✅ EC-9: without Docker the run stops before seeding with "Docker is not available …"; fewer than 4 CPUs, 8 GB memory or 40 GB free disk for Docker stop it the same way, naming what is missing.

## Bugs
None open. Found and fixed during QA:
- **B-1 (High, fixed):** the first trial on GitHub logged no plan, so the plan gate checked nothing (and the summary still said "none reads a table sequentially"). Cause: `auto_explain.log_min_duration=-1` on PostgreSQL's command line overrides `ALTER SYSTEM`, which the run uses to switch logging on. Fix: the overlay no longer sets it (it is off by default), the run checks the effective setting after switching it on and fails otherwise, and the summary marks a gate with no plans as failed.
- AC-17 failed in the first local trial (306 MB after load) with the image's old JVM settings; fixed with the settings above.

## Security
- No key or token committed: issuer keys, signatures, the test TLS certificate and gateway tokens are generated at run time (keys derived from the seed); the secret scan passes.
- The run's database password and TLS password are test-only values of the test environment, not secrets of any deployment.
- The workflow has `contents: read` only, no `secrets.` reference, `persist-credentials: false`; the release image is pulled by digest from a registry inside the job.

## Automated Tests
- Unit: `DataSetTest` (6 tests, part of every build).
- Performance run: `PerformanceRunIT` (Maven profile `performance`), on GitHub and locally.

## Screenshots
None: no visible change in the OFC (the run's summary table is a workflow summary).
