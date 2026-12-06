# QA Report: PROJ-2 CI and Test Environment (#8)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `87c83f5` (CI runs on PR #9)

## Result
**Production-ready:** Yes
- Acceptance criteria: 13 of 13 testable now passed, AC-13 is checked after the merge
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `ci.yml` runs on `pull_request` and `push` to `main`; jobs "Java 21" and "Java 25" (Temurin via `actions/setup-java`) are green on PR #9. Locally, `./mvnw -B verify` is green on JDK 21 and on Temurin 25.0.5.
- ✅ AC-2: `delivery.yml` started automatically on PR #9: configuration check, all checks from `.factory/setup.json`, image build, Trivy scan, test environment and E2E all green ("Checks, Image, Test-Umgebung").
- ✅ AC-3: Checked locally by breaking the code on purpose: a formatting change makes `spotless:check` fail with the file named, a `@Nullable` dereference makes the compile fail with `[NullAway] dereferenced expression 's' is @Nullable`. In `ci.yml` each gate is its own step that also runs after an earlier failure, and the summary step writes a table with every gate and its result and names the failing gates in the error. The factory-pipelines check job does the same for the `setup.json` checks.
- ✅ AC-4: `hadolint --failure-threshold error Dockerfile` reports nothing (also no warnings). Runtime stage `eclipse-temurin:21-jre-noble`, user 10001, `ARG GIT_COMMIT` / `ARG APP_VERSION` (labels and `ofc version`), `JAVA_OPTS` with `-XX:MaxRAMPercentage=60`, `CMD ["ofc", "serve"]`; the `migrate` service runs `ofc migrate` from the same image in CI.
- ✅ AC-5: CI log: `db` and `s3` healthy, `s3-bucket` and `migrate` exited successfully, `ofc` started with `mem_limit: 512m`; the pipeline's health step got 200 from `/livez` and `/readyz`.
- ✅ AC-6: `OfcTest.serveStartsWithoutTheDatabaseAndIsNotReady` starts `ofc serve` with an unreachable PostgreSQL: `/livez` 200, `/readyz` 503 without details. Also checked by hand with the runnable JAR: `/livez` 200, `/readyz` 503 after 2.0 s. The test environment itself cannot stop PostgreSQL in the middle of a run (the pipeline runs only the `e2e` command); PROJ-3 AC-12 adds that.
- ✅ AC-7: `DatabaseIntegrationTest` (embedded PostgreSQL 19, Flyway migrations, idempotence, readiness) passes in `factory-verify` (job container, no Docker) and in both CI workflows.
- ✅ AC-8: `OperationsE2EIT` ran in the CI test environment against the built image (`BASE_URL=http://localhost:8080`): 2 tests passed, including `/openapi.json` validated against the official OpenAPI 3.1 schema (2022-10-07).
- ✅ AC-9: `.factory/setup.json` contains `delivery-config`, `workflows`, `dockerfile`, `compose-test`; all green in `factory-verify` and in CI.
- ✅ AC-10: `.github/dependabot.yml` with weekly updates for `maven` (root POM, all modules), `github-actions` and `docker`; valid against the Dependabot schema. Commit prefixes `build(deps)` / `ci(deps)` pass the conventional-commit check.
- ✅ AC-11: `ci.yml` pins `actions/checkout`, `actions/setup-java` and `actions/upload-artifact` to full commit SHAs with the version as a comment; `permissions: contents: read` only.
- ✅ AC-12: Both workflows have `paths-ignore` for `docs/**`, `features/**` and `*.md`; the managed workflows (commit messages, secret scan) have no path filter and keep running.
- ⏳ AC-13 _(after merge)_: `.factory/delivery.json` is unchanged and has only `test`, so `deploy_on_push` is false and the deploy jobs are skipped (as on the PR run). Visible on the first push to `main`.
- ✅ AC-14: Only recognisable test values (`test-only-db-password`, `test-only-minio-password`, user `ofc-test`); no keys or tokens in the repository. gitleaks green locally and in CI.

## Edge Cases
- ✅ EC-1: `e2e` is `./mvnw -B -pl off-catalogue-e2e verify` (failsafe, active only with `BASE_URL`); the image contains `off-catalogue-server/target/ofc.jar`.
- ✅ EC-2: Green on Java 25 without changes; the matrix keeps both versions and uses `fail-fast: false`.
- ✅ EC-3: No JDK selection in `.factory/setup.json`; the pipeline set up Temurin from `.java-version`.
- ✅ EC-4: Embedded PostgreSQL 19 starts in the factory job container without extra packages, so `.factory/Dockerfile` is unchanged.
- ✅ EC-5: The OFC has no S3 client yet and `/readyz` checks only the database; MinIO plays no part in readiness.
- ✅ EC-6: CI runs on every PR including Dependabot's; nothing merges automatically (no auto-merge configured).

## Bugs
- None open. Found and fixed during the build: the first CI run on Java 21 failed because the runner could not download the Maven distribution (network). `ci.yml` now downloads Maven with retries before the gates, so a network failure no longer shows up as a failed gate.

## Security
- No findings. Passwords are read from files; `DatabaseSettings.toString()` never prints the password (tested); readiness logs only the SQL state, the `/readyz` body has no details; the image runs as non-root; Trivy (CRITICAL) found nothing.

## Automated Tests
- Unit/integration: core 9 tests (including embedded PostgreSQL), server 22 tests (endpoints, commands, exit codes, OpenAPI validation, AC-6 case with real HTTP); coverage gates core 90 %/85 %, server 80 %/70 % met.
- E2E: `OperationsE2EIT` (2 tests) against the image in the CI test environment.

## Screenshots
- No UI changes; the evidence is in the CI runs of PR #9.
