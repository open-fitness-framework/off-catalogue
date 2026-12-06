# PROJ-3: Health Check

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-06

## Dependencies
- PROJ-2 (CI and test environment)
- PROJ-4 (Artifact store: database and blob store exist)
- PROJ-5 (Gateway authentication: gateway configuration and JWKS caching exist)

## Prerequisites (human)
- [x] List of health components in `docs/operations.md` (section "Health") confirmed: `db` (critical), `storage` (critical), `gateway-jwks` (not critical, only with a gateway)

## User Stories
- As the combined deployment's pipeline I want to check after every deploy whether the OFC is ready and runs the right commit so that I can roll back automatically on failure.
- As an operator I want to see the state of every main component in a protected place so that I quickly know what failed when an alert comes in.

## Out of Scope
- Heartbeats, alerts and log shipping (combined deployment project)
- App metrics (`/metrics`, PROJ-13)

## Acceptance Criteria
- [ ] AC-1: Given the OFC runs, when `/livez` is requested, then it answers HTTP 200, even if a dependent component is down.
- [ ] AC-2: Given `db` and `storage` are up and the newest Flyway migration in the image is applied, when `/readyz` is requested, then it answers HTTP 200; otherwise HTTP 503. In both cases the body contains no details about components or errors.
- [ ] AC-3: Given a request to `/health` without an `Authorization` header or with a wrong token, then the OFC answers HTTP 401 without details.
- [ ] AC-4: Given a request to `/health` with `Authorization: Bearer <token>`, where the token equals the content of the file named by `HEALTH_TOKEN_FILE`, then the OFC answers JSON with `status`, `version`, `commit` and `checks`; `checks` has exactly one entry per configured component (`db`, `storage`, and `gateway-jwks` only when a gateway is configured), each with `status`, `critical` and `latencyMs` or `error`.
- [ ] AC-5: Given a critical component is down, when `/health` is requested, then `status` is `down` and the response is HTTP 503; if only a non-critical one is down, `status` is `degraded` and the response is HTTP 200.
- [ ] AC-6: Given `db` is checked, then it passes only if `SELECT 1` succeeds within its time limit and the newest migration in the image is applied.
- [ ] AC-7: Given `storage` is checked with the S3 blob store, then it passes only if the bucket is reachable with the configured credentials and accepts writes, checked without leaving any object behind and working with object lock enabled; with the filesystem blob store, the directory must be readable and writable.
- [ ] AC-8: Given a gateway is configured, then `gateway-jwks` is `up` while the gateway JWKS cache (PROJ-5) holds a copy younger than `OFC_GATEWAY_JWKS_MAX_AGE`, and `down` otherwise; it is never critical, so while it is down `/health` answers `status: degraded` with HTTP 200 and `/readyz` keeps answering 200.
- [ ] AC-9: Given a component does not respond, when `/health` or `/readyz` is requested, then it counts as `down` with `error: "timeout"` after at most 3 seconds, and the endpoint answers within at most 5 seconds.
- [ ] AC-10: Given the image was built with `GIT_COMMIT` and `APP_VERSION`, then `/health` returns exactly these values in `commit` and `version`.
- [ ] AC-11: Given a `HEALTH_TOKEN` environment variable is set, then the OFC refuses it with a startup log message and reads the token only from `HEALTH_TOKEN_FILE`.
- [ ] AC-12: Given the E2E tests in CI, then they cover all three endpoints, including 401 without a token, and a stopped PostgreSQL and a stopped MinIO (each caused in the test environment), each leading to `/readyz` 503 while `/livez` stays 200.
- [ ] AC-13: Given a health request, then neither the token nor component credentials appear in the response or the log.

## Edge Cases
- EC-1: A component from `health.components` is not configured in a given deployment (e.g. no gateway) → it is left out of `checks`, not reported as down.
- EC-2: `HEALTH_TOKEN_FILE` is not set or not readable → `/health` always answers 401, the OFC still starts.
- EC-3: Many concurrent requests to `/health` → checks do not run several times in parallel against the same component (a short cache of a few seconds is allowed).
- EC-4: A migration in the image is not yet applied (`ofc migrate` has not run) → `db` is down and `/readyz` answers 503 until it has run.

## Technical Requirements (optional)
- Format and rules: Software Factory conventions, section health check.
- Compose healthcheck in `deploy/compose.test.yml` on `/livez`.
- Health endpoints are described in `openapi.yaml`.

## Open Questions
- [ ] _none_

## Product Decisions
- `/readyz` and `/livez` stay public without details, `/health` only with a token (2026-12-06).
- Built after PROJ-4 and PROJ-5, because its components only exist then (2026-12-06).
- The `storage` check leaves no object behind, because the deployment may run the bucket with object lock, where probe objects could never be deleted (2026-12-06).
- Revision after the `/to-factory` pre-check: AC-8 now follows `docs/operations.md` (section "Health"): `gateway-jwks` is up while the PROJ-5 cache holds a copy younger than its max age, because that is exactly when writes can still be authenticated, and it is never critical. AC-12 tests a stopped PostgreSQL and a stopped MinIO separately, because the storage check is what this feature adds (2026-12-06).
