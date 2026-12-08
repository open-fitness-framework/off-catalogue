# PROJ-10: Performance at Scale

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-2 (test environment: the image with PostgreSQL and MinIO in `deploy/compose.test.yml`, 512 MB limit)
- PROJ-4 (pinned retrieval, metadata, versions list, resolution)
- PROJ-6 (profile and definition publication: the stored rows of profiles)
- PROJ-7 (report ingest: the ingest budget, the stored rows of reports, equivocation)
- PROJ-8 (search: the binding and requirements searches)
- PROJ-9 (issuer directory: reported, not budgeted)
- PROJ-12 (withdrawal and legal deletion: withdrawn rows and tombstones in the data set, the `withdrawn` search parameter, `410` for deleted digests)
- PROJ-14 (release workflow: runs this job before publishing)

## User Stories
- As the maintainer I want every release to be checked against 1 million reports so that the OFC meets the PRD's budgets at the scale it was designed for.
- As an evaluator or agent (e.g. the OVA request builder) I want searches by snapshot and by requirements to stay fast with a full catalogue so that building an evaluation request is not slowed down by the catalogue.
- As the operator of the combined deployment I want to know the OFC's memory at idle and under load, and the PostgreSQL settings the budgets were measured with, so that I can size the deployment.
- As a developer (or the factory) I want to start the same run by hand on a branch, on GitHub or on my own machine with Docker, so that I can check a change that might affect performance before a release.

## Out of Scope
- Running the 1M job on every pull request or on a schedule (the per-feature `EXPLAIN` tests on 100,000 rows in embedded PostgreSQL stay the guard in every build)
- Budgets for requests other than the four of the PRD; throughput targets; load tests beyond the concurrent phase of AC-15
- Comparing local latencies with the PRD budgets: only a run on a GitHub-hosted runner checks them
- Uploads and downloads of large blobs (the memory tests of PROJ-4 and PROJ-16 cover them)
- Trends or history across runs, dashboards, alerts
- Tuning or sizing the combined deployment beyond the recommended PostgreSQL settings (AC-18)
- Performance of the pages and the DCAT view (PROJ-15)

## Acceptance Criteria

**Running the job**
- [ ] AC-1: Given the performance workflow is started manually for a branch, or by a release run or a manually started dry run of the release workflow (PROJ-14), then it builds or takes the image of that run, starts the test environment with the OFC limited to 512 MB, seeds the data set (AC-4), brings the database to rest (AC-21), runs AC-6 to AC-17 and finishes within 45 minutes on a standard GitHub-hosted runner.
- [ ] AC-2: Given a release run (PROJ-14), then the performance job runs with exactly the image that will be published, before the approval is requested; if it fails, nothing is published. A dry run started by a pull request (PROJ-14 AC-14) does not run it.
- [ ] AC-3: Given a machine with Docker (Docker Desktop on Windows and macOS included) and the minimum resources documented in `docs/operations.md`, when the documented command is run in a working copy, then it builds the image from the working copy, runs the same data set, plan gate, measurements and memory checks as AC-1 (AC-4 to AC-17 and AC-21) with the same rules, and writes the summary and the results of AC-19 to files. The summary is marked as a local run, with the machine's CPU count and memory, and says that its latencies are not the budget check of the PRD, which only a run on a GitHub-hosted runner makes.

**Data set**
- [ ] AC-4: Given a run, then the data set is generated at run time from a fixed seed (the same seed gives the same data): 1,000,000 reports with 10 statements each, including an equivocating variant for 1 % of the report ids; 1,000 issuers, one of them holding 20 % of the reports; 100,000 snapshots of 20,000 assets with about 10 reports each, plus one snapshot with 10,000 reports; 500 definitions, which the statements pin; 1,000 profiles with 50 requirements each. A tenth of the reports and of the profiles are withdrawn, and 5,000 reports are legally deleted (only their tombstones remain), as in PROJ-12's `EXPLAIN` tests. No data file is committed.
- [ ] AC-5: Given the generator's documents for a small data set (at least 100 reports, signed by the test issuer, and 10 profiles with their definitions), when they are ingested and published through the API into an empty database, a tenth of the reports and of the profiles are withdrawn through the API and five reports are deleted with `ofc artifact delete`, then the stored rows equal the rows the seeding writes for the same documents, withdrawals and deletions, apart from the times the OFC sets when storing, so that the 1M data set is what the OFC would have stored.
- [ ] AC-21: Given seeding has finished, when the measurements of AC-8 start, then the database is at rest, as a catalogue in service: every seeded table has been vacuumed and analysed, no autovacuum worker is running, a checkpoint has written the load to disk, and every seeded table, its TOAST table and their indexes have been read into memory once. The summary shows the time of each part, how much was read and the machine's memory. A step that does not finish within 10 minutes fails the run and is named.

**Query plans (hard gate)**
- [ ] AC-6: Given the run, then every distinct SQL statement the OFC executes during AC-8 to AC-15 is recorded, and its plan with the parameters it ran with is checked against the 1M data set: none uses a sequential scan on the report, statement, profile, issuer, artifact, ownership, withdrawal or tombstone tables. A statement that does fails the run and is named in the summary with its plan.
- [ ] AC-7: Given a statement on these tables that AC-8 to AC-15 never run (e.g. a refusal path), then it is not part of this gate; the per-feature `EXPLAIN` tests on 100,000 rows still cover it.

**Latency budgets**
- [ ] AC-8: Given a request shape, then its latency is measured from the runner over the published port, sequentially by one client, after at least 50 warm-up requests, over at least 500 requests with values drawn from the data set; the summary shows p50, p95 and p99 for each shape.
- [ ] AC-9: Given the snapshot-binding searches (`GET /v1/reports` with `snapshotId`, with `assetId`, with `representationId`, with `digest` and `digestKind`, and the first page of the 10,000-report snapshot), then their p95 is measured against the budget of 50 ms.
- [ ] AC-10: Given the requirements searches (`GET /v1/reports` with `profile`, `profileDigest` and `snapshotId` for a profile with 50 requirements, and `POST /v1/reports/search` with 50 statements and `snapshotId`, each also for the 10,000-report snapshot), then their p95 is measured against the budget of 200 ms.
- [ ] AC-11: Given pinned retrieval (`GET /artifacts/sha256/{hex}` of a report, a profile and a definition, drawn at random from the whole data set), then the p95 of each is measured against the budget of 20 ms.
- [ ] AC-12: Given ingest of new, correctly signed reports from a test issuer whose JWKS is served in the test environment and already cached by the OFC (as in PROJ-7's E2E tests), then the p95 of `POST /v1/reports` is measured against the budget of 200 ms.
- [ ] AC-13: Given a budgeted shape whose p95 is at most its budget, then it passes; above the budget and at most twice the budget, the run passes and the summary marks the shape as over budget; above twice the budget, the run fails.
- [ ] AC-14: Given the other reads (`POST /v1/reports/search` without binding filters, `GET /v1/reports` by `issuer` and by `definition` with and without `parameters`, the unfiltered first page and a page with cursor, `GET /v1/profiles` by `purpose` and by `definition`, `GET /v1/issuers` with and without `prefix`, metadata, versions list and resolution, the searches of AC-9 and AC-10 with `withdrawn=include`, and `GET /artifacts/sha256/{hex}` of a deleted digest, which answers `410`), then they are measured as in AC-8 and shown in the summary without a budget; they fail the run only through AC-6 or AC-15.

**Load and memory**
- [ ] AC-15: Given the concurrent phase, when 16 clients send a mix of the requests of AC-9 to AC-12 and AC-14 for 2 minutes, then no response is a `5xx`, the OFC container is not killed or restarted and stays within its 512 MB limit; the summary shows the requests per second and the p95 of the phase without a budget.
- [ ] AC-16: Given the OFC has started against the seeded database and received no request other than the test environment's liveness check for 60 seconds, then the resident memory (RSS) of the OFC process is at most 256 MB.
- [ ] AC-17: Given the concurrent phase has ended and the OFC has received no request other than the test environment's liveness check for 2 minutes, then the RSS of the OFC process is again at most 256 MB. Settings of the image that make the JVM return memory after load are part of this feature and apply to every use of the image.

**Results and documentation**
- [ ] AC-18: Given the test environment of the run, then PostgreSQL runs with the settings `docs/operations.md` recommends to the combined deployment as its minimum (e.g. memory for shared buffers and work memory), and `docs/operations.md` lists them with the runner's resources as the conditions under which the budgets hold.
- [ ] AC-19: Given a finished run, then its summary has one table with every shape, its samples, p50, p95, p99, its budget and its state (passed, over budget, failed), the RSS values of AC-16 and AC-17, the result of AC-15 and every failed plan of AC-6, and the same results as JSON; on GitHub the table is the workflow summary and the JSON an artifact kept for 90 days.
- [ ] AC-20: Given `docs/stack.md` and `docs/operations.md`, then they say when the performance job runs (manually and in releases, not on pull requests), what it gates, how to start it on a branch on GitHub, and how to run it locally (AC-3) with the minimum resources; `docs/stack.md` no longer calls it a CI job of every build.

## Edge Cases
- EC-1: A runner noticeably slower than usual → shapes between 1× and 2× their budget are marked over budget, and the run still passes; the maintainer sees it before approving a release.
- EC-2: A new query added by a later feature runs a sequential scan only at 1M rows (its 100,000-row test passed) → the run fails at AC-6 and names it, on GitHub and locally.
- EC-3: Seeding does not finish within the time limit → the run fails with a message naming the step; nothing is published in a release.
- EC-4: The OFC is killed for lack of memory during the concurrent phase → the run fails, naming the phase and the container's exit reason.
- EC-5: A drawn value matches no report (e.g. a `digest` filter) → the measured request returns an empty list; at least 90 % of the requests of each search shape return at least one item, so that the budgets are measured on real results.
- EC-6: The 10,000-report snapshot with a profile → the first page (100 items) is measured, not all 100 pages.
- EC-7: The test issuer's JWKS is not cached yet → the warm-up requests of AC-12 cache it; only later requests count.
- EC-8: A run on a branch or working copy whose migrations differ from `main` → the data set is seeded for that schema.
- EC-9: A local machine with less than the documented minimum resources, or without a running Docker engine → the command stops before seeding and says what is missing.
- EC-10: The seeded tables and indexes are larger than the memory the machine has free → AC-21 still reads all of them; the largest are read first, so the indexes and small tables stay in memory, and the summary shows the size next to the machine's memory.

## Technical Requirements (optional)
- The run is the project's own code (e.g. in `off-catalogue-e2e`), which the workflow and the local command start alike; the workflow only starts it and publishes its summary and JSON.
- The data set is generated by the project's own code at run time; rows are written in bulk (e.g. `COPY`) rather than through the API, except for the ingest measurements.
- AC-21 uses PostgreSQL's own means (`VACUUM`, `CHECKPOINT`, the `pg_prewarm` extension shipped with PostgreSQL) in the test environment's database; nothing of it goes into the OFC image or its migrations.
- If the run shows a plan with a sequential scan, a missed budget or a memory overrun on the current code, fixing it (indexes, queries, JVM settings) is part of this feature.
- PROJ-12 and PROJ-13 were merged before this feature: the data set and the request shapes include PROJ-12's withdrawals and tombstones (AC-4 to AC-6, AC-14); PROJ-13 adds no table or read to measure, and the run uses the test environment as it is, metrics included. Features merged after this one (e.g. PROJ-15's `GET /v1/definitions`) extend the data set and the request shapes where they add tables or reads.

## Open Questions
- [ ] _none_

## Product Decisions
- The 1M run starts manually and in every release (also in a manually started dry run), not on pull requests or on a schedule; the 100,000-row `EXPLAIN` tests of each feature stay the guard in every build (2026-12-07).
- Query plans are the hard gate. The four PRD budgets fail the run only above twice the budget; between one and two times the budget the summary marks them, so that a noisy shared runner cannot block a release while a real slowdown is visible before the approval (2026-12-07).
- The data set has realistic skew: one big issuer, a 10,000-report snapshot, equivocating variants and profiles with 50 requirements, because skew decides query plans and worst cases; it is generated from a fixed seed so that runs are comparable (2026-12-07).
- Only the four PRD shapes have budgets; every other read is measured and shown, and covered by the plan gate (2026-12-07).
- Latency is measured sequentially; a separate 2-minute phase with 16 clients checks errors and the 512 MB limit. Idle RSS of at most 256 MB holds after start and again after load, so that the combined deployment can size the OFC by its idle memory (2026-12-07).
- The plan gate covers every statement the OFC actually runs during the measurements, so that new queries are checked without anyone maintaining a list (2026-12-07).
- The same run can be started locally with Docker, so that developers get quick feedback without waiting for a runner. The plan and memory gates mean the same on any machine; local latencies are labelled as local, and only the GitHub-hosted run, which the release uses, checks the PRD budgets, because the PRD states them for the CI runner (2026-12-07).
- PROJ-12 was merged before this feature, so the data set holds a tenth of the reports and of the profiles withdrawn and 5,000 tombstones, the proportions of PROJ-12's `EXPLAIN` tests, and the plan gate covers the withdrawal and tombstone tables: the release then checks at 1M reports PROJ-12's design claim that its plans stay the same with a tenth withdrawn (2026-12-07).
- The latencies are measured on a database at rest (AC-21). Two of seven runs on GitHub (7 and 8 December 2026) failed `assetId` at 138 and 106 ms p95, while the same image passed on a re-run at 43 and 38 ms. In the failed runs the median stayed normal and only the slow tail grew (p99 up to 360 ms); the same endpoint on the 10,000-report snapshot stayed at 11 ms p95, and the same random searches three minutes later were two to four times faster. The searches measured first had waited for disk reads while PostgreSQL was still writing the 10 GB load (checkpoint, autovacuum) and nothing random was cached. A catalogue in service never sees such a load right before its traffic, so the run first brings the database to rest; the budgets, the 2× limit and the plan gate stay unchanged (2026-12-08).
