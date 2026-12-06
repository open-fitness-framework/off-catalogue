# Design: PROJ-2 CI and Test Environment

**Spec:** [spec.md](spec.md)

## A) Components

```
Repository
+-- Dockerfile                       image: builds the runnable JAR, runs it on Temurin 21 JRE as non-root
+-- .dockerignore                    from factory-pipelines templates/dockerignore, plus build output
+-- deploy/compose.test.yml          CI test environment
|   +-- db          PostgreSQL 19 (same major as the embedded test database)
|   +-- s3          MinIO (pinned by digest)
|   +-- s3-bucket   one-off step: creates the test bucket
|   +-- migrate     the built image running "ofc migrate"
|   +-- ofc         the built image running "ofc serve", 512 MB limit, port 8080
+-- .github/
|   +-- workflows/ci.yml             project-owned: Java 21 + 25 matrix, one row per quality gate in the summary
|   +-- workflows/delivery.yml       factory-pipelines caller: pull_request and push triggers switched on
|   +-- dependabot.yml               weekly: Maven, GitHub Actions, Docker
+-- .factory/setup.json              new checks dockerfile, compose-test; new command e2e
+-- off-catalogue-core
|   +-- db: connection pool, database readiness probe, Flyway migrations runner
|   +-- db/migration: first migration (baseline)
+-- off-catalogue-server
|   +-- cli: "ofc" with the subcommands serve, migrate, version
|   +-- HTTP: /livez, /readyz, /openapi.json (from openapi/openapi.yaml)
|   +-- runnable JAR (all libraries in one file)
+-- off-catalogue-e2e
    +-- first E2E tests against BASE_URL: /openapi.json is a valid OpenAPI 3.1 document, /livez and /readyz answer 200
```

## B) Data Model

No catalogue data yet. The first migration is a baseline without tables: it only starts the Flyway schema history, so that `ofc migrate` has something real to apply and PROJ-3 can check "the newest migration in the image is applied". The tables come with the features that need them (PROJ-4 onwards).

Configuration (environment variables, names from `docs/operations.md`):
- `PORT` (default 8080): HTTP port of `ofc serve`, bound to all interfaces
- `OFC_DATABASE_URL` (JDBC URL without credentials), `OFC_DATABASE_USER`, `OFC_DATABASE_PASSWORD_FILE` (path of a file with the password)
- `JAVA_OPTS` in the image: JVM options, default heap via `-XX:MaxRAMPercentage`
- The S3 variables (`OFC_BLOB_STORE`, `OFC_S3_*`, `OFC_S3_SECRET_ACCESS_KEY_FILE`) are already set in the test environment; the OFC reads them from PROJ-4 on.

## C) Technical Decisions

- **The image builds the JAR itself (two stages).** A build stage with the Temurin 21 JDK runs the Maven Wrapper; the runtime stage only gets the JRE and the JAR. So the image is the same wherever it is built, not only after the CI checks have produced a JAR.
- **`ofc` is a small launcher script in the image.** It starts the JAR with `JAVA_OPTS`. The default command is `ofc serve`; the combined deployment runs `ofc migrate` from the same image by overriding the command.
- **Heap sized by the container.** `-XX:MaxRAMPercentage=60` leaves room for metaspace, threads and buffers inside the 512 MB limit; `-XX:+ExitOnOutOfMemoryError` lets the orchestrator restart a broken process.
- **`/readyz` checks only the database.** One connection from the pool, checked with a 2-second limit; 503 when it fails. MinIO is not part of readiness before PROJ-4 (EC-5). `/livez` never touches a dependency. Both bodies carry no details. PROJ-3 extends this to the full health standard.
- **The OFC starts without a database.** The connection pool does not connect at startup, so `ofc serve` comes up and answers `/livez` 200 and `/readyz` 503 while PostgreSQL is unreachable (AC-6).
- **`/openapi.json` comes from the hand-written `openapi.yaml`.** It is read once at startup and served as JSON. The document is checked against the official OpenAPI 3.1 schema in a unit test of the server module and again in the E2E test against the running image.
- **Embedded PostgreSQL for tests.** The core's integration test starts PostgreSQL 19 from the embedded binaries and applies the migrations; it needs no Docker, so it runs in `factory-verify` and in CI alike. The test environment uses the same major version.
- **MinIO from Chainguard, pinned by digest.** MinIO no longer publishes community images on Docker Hub or Quay; Chainguard builds MinIO from source and publishes it publicly. The `-dev` variant is used because it contains `mc` and `wget`, which the bucket step and the health check need. The digest pins the exact image; credentials are recognisable test values.
- **Test credentials as files.** The database and MinIO passwords reach the containers as files from compose `configs` with obvious test values (`…_FILE` convention), never as real secrets.
- **CI shows every gate.** `ci.yml` runs format (Spotless), compile (Error Prone, NullAway, `-Werror`) and `./mvnw -B verify` (enforcer, tests, coverage) as separate steps; a red step does not skip the following ones, and a final summary table lists each gate with its result. The matrix does not stop the other Java version when one fails.
- **Docs-only changes skip both workflows** with the same `paths-ignore` list; the managed required checks (commit messages, secret scan) are separate workflows and always run.

## D) Dependencies

- `off-catalogue-core`: HikariCP (connection pool), PostgreSQL JDBC driver, Flyway with its PostgreSQL module (migrations); test: embedded PostgreSQL
- `off-catalogue-server`: Javalin (HTTP), picocli (commands), Jackson YAML (read `openapi.yaml`), Logback (logs on stdout); test: embedded PostgreSQL, json-schema-validator
- `off-catalogue-e2e`: Jackson, json-schema-validator, JUnit, AssertJ (test only)

All versions are already declared in the parent POM by `/init`; only Jackson's YAML module comes from the Jackson BOM.

## E) Backend Needed?

Yes, a skeleton: `ofc serve` with the health and OpenAPI endpoints and `ofc migrate`, because the pipeline's test environment starts the image and checks `/livez` and `/readyz`.

## F) Operations

- **New dependencies → health check:** none new. `db` (critical) gets its first, minimal readiness check; `storage` is started in the test environment but checked only from PROJ-3/PROJ-4 on.
- **New state → `state`:** none (`state: []` stays, see `docs/operations.md`).
- **New secrets (names only):** none new. `OFC_DATABASE_PASSWORD_FILE` and `OFC_S3_SECRET_ACCESS_KEY_FILE` are already listed; in the test environment they point to files with test values.
- **Feature flag:** none.
- **Pipeline:** `delivery.yml` gets only the `pull_request` and `push` (`main`) triggers with `paths-ignore`; `.factory/delivery.json` stays unchanged, so a push to `main` builds and tests the image and deploys nothing.

## Decision Log

- **Decision:** two-stage Dockerfile that builds the JAR | **Alternative:** copy the JAR built by the CI checks | **Trade-off:** a few minutes more per image build (reduced by the build cache) for an image that does not depend on earlier steps (2026-12-06)
- **Decision:** Chainguard MinIO pinned by digest | **Alternative:** a community fork image, or an S3 emulator other than MinIO | **Trade-off:** the digest has to be bumped by hand (Dependabot does not read compose files); in return a maintained build of the real MinIO (2026-12-06)
- **Decision:** separate gate steps plus `./mvnw -B verify` in `ci.yml` | **Alternative:** only `./mvnw -B verify` | **Trade-off:** format and compile run twice per job; in return the summary names the failing gate and shows every gate's result (2026-12-06)
- **Decision:** health bodies as tiny JSON (`{"status":"up"}` / `{"status":"down"}`) | **Alternative:** empty bodies | **Trade-off:** none for the pipeline (it only checks the status code); PROJ-3 may refine the format (2026-12-06)

## Implementation

- **Core** (`…catalogue.db`): `Database` (HikariCP pool that never connects at creation, 2 s connection timeout), `DatabaseReadiness` (connection plus validity check, only the SQL state is logged), `Migrations` (Flyway, `classpath:db/migration`), `DatabaseSettings` (never prints the password). First migration `V1__baseline.sql` without tables. `DatabaseIntegrationTest` runs on embedded PostgreSQL 19 in the normal test phase, so it is part of `./mvnw -B test` and `verify`.
- **Server**: `ofc` with `serve`, `migrate`, `version` (picocli; exit codes 0/2/3 as in the design system; every option also as an environment variable). `CatalogueServer` serves `/livez`, `/readyz` (`Cache-Control: no-store`, body only `{"status":"up"|"down"}`) and `/openapi.json`. Logs are JSON lines through Logback's `JsonEncoder`. The shade plugin builds `off-catalogue-server/target/ofc.jar`.
- **Image**: two stages; the launcher script `off-catalogue-server/src/main/docker/ofc` is a file instead of a Dockerfile heredoc, because hadolint 2.12 (used by the pipeline) cannot parse heredocs. User `ofc` (uid 10001).
- **Test environment**: passwords for PostgreSQL and the OFC reach the containers as files from compose `configs`; MinIO itself gets its test password as an environment variable, because its `…_FILE` variables only read Docker swarm secrets.
- **Convergence**: `jakarta.annotation-api` is pinned to 2.1.1 in the parent POM, because Jetty (via Javalin) pulls two versions.
- **Coverage gate** for `off-catalogue-server`: 80 % lines, 70 % branches.
- Checked locally on Java 21 and Java 25 (Temurin 25.0.5): `./mvnw -B verify` green on both.
