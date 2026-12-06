# Design: PROJ-3 Health Check

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- health
|   +-- HealthCheck            one component: name, critical yes/no, the check itself
|   +-- HealthChecks           runs the checks: 3 s limit each, all in parallel, one run per
|   |                          component at a time, results kept for 2 s, overall status
|   +-- HealthReport           overall status (up / degraded / down) and one result per component
|   +-- DatabaseHealth         `db`: SELECT 1 with a time limit + newest migration of the image applied
|   +-- StorageHealth          `storage`: asks the configured blob store to prove read/write access
|   +-- GatewayJwksHealth      `gateway-jwks`: the PROJ-5 cache holds a copy younger than its max age
+-- db/Migrations              knows the newest migration version in the image
+-- store/BlobStore            new operation "check access" in both stores:
    +-- S3BlobStore            a write that S3 must refuse after checking access (see C)
    +-- FileBlobStore          lists the directory, writes and reads a probe in tmp/, links it into sha256/, deletes both

off-catalogue-server
+-- HealthRoutes               GET /livez, /readyz, /health (token check, JSON answer)
+-- HealthToken                the token read once from HEALTH_TOKEN_FILE, constant-time comparison
+-- BuildInfo                  version and commit of the image (also used by `ofc version`)
+-- CatalogueServer            registers HealthRoutes instead of the minimal probes of PROJ-2
+-- cli/ServeCommand           builds the checks from what is configured; refuses HEALTH_TOKEN
+-- openapi.yaml               /health with a bearer scheme, HealthStatus schema

off-catalogue-e2e
+-- HealthE2EIT                /livez, /readyz, /health (401 without and with a wrong token, 200 with
|                              the token, commit = the image's revision label)
+-- ContainersE2EIT            stopped PostgreSQL and stopped MinIO: /readyz 503, /livez 200,
|                              /health names the failed component
+-- MinioBlobStoreContractE2EIT the storage check on the test bucket and on a bucket with object lock,
                               no object or version left behind

deploy/compose.test.yml        a one-off step writes a random health token at test time;
                               the OFC reads it via HEALTH_TOKEN_FILE; healthcheck on /livez
```

## B) Data Model

Nothing is stored. The only state is in memory:
- per component, the last result (status, latency or error) and when it was taken, kept for 2 seconds;
- per component, the check that is running right now, so that concurrent requests wait for it instead of starting another one.

The `/health` answer:
- `status`: `up`, `degraded` (only a non-critical component is down) or `down` (a critical one is down)
- `version`, `commit`: from the image (`APP_VERSION`, `GIT_COMMIT` build arguments)
- `checks`: an object keyed by component name; each entry has `status` (`up` / `down`), `critical`, and `latencyMs` when up or `error` when down. Only configured components appear (`gateway-jwks` only with a gateway).

`error` is a short fixed text such as `timeout`, `migrations pending`, `S3 error AccessDenied (HTTP 403)` or `no usable copy`: never a host name, credential or exception message.

## C) Technical Decisions

- **One runner for `/readyz` and `/health`:** both ask the same runner; `/readyz` looks only at the critical components (`db`, `storage`), so a missing gateway JWKS never makes the OFC unready. Same results, same cache, no double load.
- **Time limits:** every component runs on its own virtual thread; the caller waits at most 3 seconds from the start of that run and then reports `timeout`. All components run in parallel, so an endpoint answers in a little over 3 seconds at worst, inside the 5-second limit. A run that hangs is not started again until it ends; meanwhile requests get `timeout` at once (EC-3: no pile-up against a hanging component).
- **Short cache (2 s):** many probes at once trigger one check per component, not one per request (EC-3).
- **Newest migration:** the image knows the version of its newest migration (a constant, guarded by a unit test that compares it with the migration files). The `db` check passes only if Flyway's history table records that version as applied successfully; until `ofc migrate` has run, `db` is down (EC-4). Flyway itself stays out of `ofc serve`, as the stack requires.
- **S3 write check without leaving anything behind:** the check sends a PUT to a key in the store's own key space (`sha256/` followed by 64 zeros, a digest nobody can produce) with two conditions that make the store refuse it before storing: a `Content-MD5` that does not match the body, and an `If-Match` with an ETag that does not exist. S3 checks the credentials, the bucket and the write permission first, so a refusal for the body or the condition (`BadDigest`, `PreconditionFailed`, `NoSuchKey`) proves that the bucket is reachable and accepts writes from these credentials. Nothing is stored, so no object and no version appear even with object lock (where every upload must carry a `Content-MD5` anyway). Any other answer (access denied, missing bucket, no answer) means `down`. The key sits in `sha256/` so that a policy that only allows writes there still passes.
- **Filesystem check:** lists the object directory, writes and reads a small file in the store's own `tmp/` folder and hard-links it (or renames it, without hard links) into `sha256/` under a name no digest can have, as an upload does; both are deleted again. A read-only `sha256/` therefore counts as down (rework after acceptance, F-1).
- **`gateway-jwks`:** asks the PROJ-5 cache whether it holds a copy younger than `OFC_GATEWAY_JWKS_MAX_AGE` (no network call), never critical.
- **Token:** read once at start from the file named by `HEALTH_TOKEN_FILE` (trailing line end removed) and compared in constant time. No file or an unreadable or empty file: `/health` always answers 401 and a warning is logged, the OFC still starts (EC-2). A `HEALTH_TOKEN` variable is refused with an error log at start and otherwise ignored (AC-11). A 401 has an empty body and `WWW-Authenticate: Bearer`.
- **Logs:** a component that changes from up to down (or back) is logged once (`health.component_down`, `health.component_up`) with its name and error text; the token and the `Authorization` header are never logged.
- **Version and commit:** taken from the image's `OFC_VERSION` and `OFC_GIT_COMMIT`, which the `Dockerfile` sets from the `APP_VERSION` and `GIT_COMMIT` build arguments. `ofc version` uses the same source.
- **Health token in the test environment:** a one-off compose step writes a random token into the test directory outside the repository (like the test TLS material of PROJ-7). The OFC reads it through `HEALTH_TOKEN_FILE`, the E2E tests read the same file. Nothing is committed.
- **Compose healthcheck on `/livez`:** a plain shell TCP request inside the container (no curl needed in the image).

## D) Dependencies
- No new packages.

## E) Backend Needed?
Yes: the endpoints are part of the OFC server.

## F) Operations
- **New dependencies → health check:** none new; this feature adds the checks for `db` (critical), `storage` (critical) and `gateway-jwks` (not critical), as listed in `.factory/delivery.json` → `health.components`.
- **New state → `state`:** none.
- **New secrets (names only):** `HEALTH_TOKEN_FILE` (file with the health token), already listed in `docs/operations.md`; this feature documents the refusal of `HEALTH_TOKEN`.
- **Feature flag:** none.

## Decision Log
- **Decision:** S3 write check by a PUT that S3 refuses after authorisation (wrong `Content-MD5` plus a failing `If-Match`) | **Alternative:** write and delete a probe object | **Trade-off:** with object lock a probe object can never be deleted; the refused PUT proves write access only indirectly (through the order in which S3 checks a request), which holds for AWS S3 and MinIO and is tested against MinIO with and without object lock (2026-12-06)
- **Decision:** `checks` is an object keyed by component name | **Alternative:** a list with a `name` field | **Trade-off:** an object makes "exactly one entry per component" structural and is easy to read for scripts (2026-12-06)
- **Decision:** results cached for 2 s, one run per component at a time | **Alternative:** no cache | **Trade-off:** a state change shows up to 2 s late; in return probes cannot multiply the load on PostgreSQL or S3 (2026-12-06)
- **Decision:** newest migration version as a constant checked by a unit test | **Alternative:** scan the classpath or load Flyway in `serve` | **Trade-off:** one line to change with every new migration, but the test fails if it is forgotten; `serve` stays without Flyway (2026-12-06)
- **Decision:** token read once at start | **Alternative:** read the file on every request | **Trade-off:** a rotated token needs a restart, as all other mounted secrets of the OFC do (2026-12-06)

## Implementation
- Built as planned: `health` package in the core (runner, three checks), `BlobStore.checkAccess()` in both stores, `HealthRoutes`, `HealthToken` and `BuildInfo` in the server, `/health` in `openapi.yaml`, the `test-health-token` step and a `/livez` healthcheck in `deploy/compose.test.yml`.
- `DatabaseReadiness` (PROJ-2) is replaced by the `db` check; `CatalogueServer.create` now takes the health routes instead of a readiness flag.
- `db` reports `timeout` both when a query is cancelled by its time limit and when the pool gives up waiting for a connection without a more specific cause (a database that accepts the connection but never answers); a refused connection or wrong credentials show their SQL state.
- `ofc version` now leaves out the commit when the image was built without `GIT_COMMIT` (it printed `commit unknown` before).
- The 401 of `/health` has an empty body and `WWW-Authenticate: Bearer`.
