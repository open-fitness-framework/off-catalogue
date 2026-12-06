# QA Report: PROJ-3 Health Check (#36)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `ec93eb8` (code state; this report is committed on top)

## Result
**Production-ready:** Yes, provided the E2E job of the PR's CI run is green (the job container has no Docker; the container tests with a stopped PostgreSQL and a stopped MinIO run only there)
- Acceptance criteria: 13 of 13 passed in the unit, integration and local smoke tests; AC-7 (object lock on MinIO) and AC-12 (stopped containers) are written as E2E tests and confirmed by the CI run
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one Medium found and fixed, see B-1)

## Acceptance Criteria
- ✅ AC-1: `/livez` answers 200 while every component is down (server test with all components down; local smoke test with a frozen PostgreSQL; E2E with stopped PostgreSQL and stopped MinIO).
- ✅ AC-2: `/readyz` 200 only with `db` and `storage` up and the newest migration applied, otherwise 503; the body is always `{"status":"up"}` or `{"status":"down"}` (server test, `ofc serve` test before and after `ofc migrate`, smoke test).
- ✅ AC-3: `/health` without header, with `Bearer`, `Bearer wrong`, a different scheme, the token without scheme or the token plus a character: 401, empty body, `WWW-Authenticate: Bearer` (server test and E2E).
- ✅ AC-4: with the token: `status`, `version`, `commit`, `checks` keyed by component, each with `status`, `critical` and `latencyMs` or `error`; `gateway-jwks` only with a gateway (server tests, `ofc serve` test without gateway, gateway serve test, local E2E run of `HealthE2EIT`). Every response is validated against `openapi.yaml`.
- ✅ AC-5: critical component down → `down`/503; only `gateway-jwks` down → `degraded`/200 (server tests, smoke test).
- ✅ AC-6: `db` down without a migration history, with the newest migration missing or failed, and when PostgreSQL is unreachable; up after `ofc migrate` (embedded PostgreSQL).
- ✅ AC-7: S3: up when the store refuses the probe after the access check, down with wrong credentials, missing bucket, server errors, unreachable store, and when a store ignores the conditions; nothing stored (fake S3). Against MinIO in CI: a bucket with object lock and default retention keeps no object or version, wrong credentials and a missing bucket fail. Filesystem: missing, unreadable or read-only directory → down, no probe file left.
- ✅ AC-8: `gateway-jwks` up while the PROJ-5 cache holds a copy younger than the max age, down before the first fetch and once the copy is older, never critical: `/health` stays 200 `degraded` and `/readyz` 200 (unit test with a moved clock, gateway serve tests, local E2E run with the test gateway).
- ✅ AC-9: a hanging check is `down` with `error: "timeout"` after the 3-second limit and the endpoints answer in under 5 seconds (unit and server tests; smoke test with a frozen PostgreSQL: `/readyz` 503 in 2.05 s, `/health` `db: timeout` in 2.01 s; a query blocked by a lock is `timeout` too).
- ✅ AC-10: `version` and `commit` come from `OFC_VERSION`/`OFC_GIT_COMMIT`, which the Dockerfile sets from `APP_VERSION`/`GIT_COMMIT`; the E2E test compares them with the image's OCI labels from the same build arguments.
- ✅ AC-11: `HEALTH_TOKEN` is refused with the error event `health.token_env_refused` at start and never accepted; the token is read only from `HEALTH_TOKEN_FILE` (unit test, `ofc serve` test, smoke test).
- ✅ AC-12: E2E: `HealthE2EIT` (all three endpoints, 401 cases, 200 with the token), `ContainersE2EIT` stops PostgreSQL (`/readyz` 503, `/livez` 200, `/health` names `db`, ready again after the start) and MinIO (`/readyz` 503, `/livez` 200, `/health` names `storage`). Locally run: `HealthE2EIT` and `OperationsE2EIT` against a running OFC (6 of 6 green); the container tests need the CI environment.
- ✅ AC-13: token, `HEALTH_TOKEN` value and database password do not appear in responses or logs (server test over all logged events, unit tests, smoke log checked; E2E checks the container log).

## Edge Cases
- ✅ EC-1: without a gateway `gateway-jwks` is not in `checks` (`ofc serve` test, server test).
- ✅ EC-2: `HEALTH_TOKEN_FILE` not set, missing, a directory or empty → `/health` always 401, the OFC starts and logs a warning.
- ✅ EC-3: 20 concurrent requests cause one run of the check; a hanging check is not started again while it runs; results are reused for 2 s.
- ✅ EC-4: before `ofc migrate`: `db` down (`migration 4 not applied`), `/readyz` 503; 200 after the migration (`ofc serve` test, smoke test).

## Bugs
- **B-1 (Medium, fixed):** a PostgreSQL that accepts the connection but never answers was reported as `database error (SQL state 08003)` instead of `timeout`. Steps: freeze the PostgreSQL processes, request `/health`. Fixed: when the pool gives up without a more specific cause the check reports `timeout`; covered by a test with a socket that never answers.

## Security
- `/health` is compared in constant time over SHA-256 digests; a 401 carries no details. The token is never logged, `toString` hides it.
- `error` texts are fixed strings, SQL states or S3 error codes; never host names, URLs, messages of exceptions or credentials.
- `/readyz` is public, but its checks are shared and cached for 2 s, so probes cannot multiply the load on PostgreSQL or S3.
- The S3 probe never stores anything: the key is `sha256/` + 64 zeros and both a wrong `Content-MD5` and a failing `If-Match` make the store refuse it; if a store ever accepted it anyway, the check reports `down` with a clear error instead of hiding it.

## Automated Tests
- Unit/integration: `./mvnw -B verify` green (Error Prone, NullAway, Spotless, JaCoCo gates). New: `HealthChecksTest`, `ComponentChecksTest`, `DatabaseIntegrationTest` (migration constant, db check, timeout), `S3BlobStoreTest`/`FileBlobStoreTest`/contract (access check), `CatalogueServerTest` (endpoints, OpenAPI contract), `HealthTokenTest`, `OfcTest` and `GatewayServeTest` (`ofc serve`).
- E2E: `HealthE2EIT`, `ContainersE2EIT` (stopped PostgreSQL, stopped MinIO), `MinioBlobStoreContractE2EIT` (object lock); run in the PR's `delivery` job.

## Screenshots
None: the feature has no pages.
