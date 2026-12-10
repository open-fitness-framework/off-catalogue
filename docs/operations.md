# Operations: off-catalogue

> Created by `/init` on 2026-12-06. Basis: the Software Factory operations conventions (`conventions/README.md` in the factory repo).
> **This project does not deploy the OFC.** It delivers an OCI image. The OFC runs as part of a combined OFE + OFC + OVA deployment (its own project, not yet set up), which owns environments, hosts, secrets, backups, the authentication gateway and monitoring. This project builds everything the *application* has to provide for that: the image, migrations, health endpoints, structured logs and metrics. Every deviation is listed under "Deviations" with a reason.
> **Never put secret values here**, only their names.

## 1. Environments and placement

| Environment | Host | Domain | Port (127.0.0.1) | Trigger | Data |
|---|---|---|---|---|---|
| test | GitHub runner (CI only) | – | – | every PR (from PROJ-2) | synthetic test data and test keys generated at test time (`deploy/compose.test.yml`, test fixtures) |
| test (performance) | GitHub-hosted runner, or a machine with Docker | – | – | releases, release dry runs started by hand, by hand on a branch (PROJ-10) | 1 million synthetic reports generated at run time from a fixed seed (`deploy/compose.test.yml` + `deploy/compose.perf.yml`) |
| staging | – (combined deployment project) | – | – | – | – |
| production | – (combined deployment project) | – | – | – | – |

The test bucket `ofc-test` is created with versioning and object lock, default retention 1 day in governance mode (PROJ-12), like the production bucket; the test credential is MinIO's root user and may bypass it. The test environment runs the OFC image (`ofc migrate`, then `ofc serve`, reachable at `http://localhost:8080`, container memory limit 512 MB) with PostgreSQL and MinIO. Credentials there are recognisable test values, not secrets. PostgreSQL (`5432`) and MinIO (`9000`) are published on the runner, so that the E2E tests seed the artifact store directly (PROJ-4); the memory and MinIO-down tests control the containers with the runner's `docker` command. The OFC there has a test gateway configured (PROJ-5): the E2E tests generate ES256 and RS256 keys at test time and serve their JWKS from the runner on port `8099`; the container reaches it as `host.docker.internal` (on `OFC_FETCH_ALLOWED_HOSTS`). For report ingest (PROJ-7), the one-off step `test-tls` runs `deploy/test-tls.sh` with the image's `keytool` before the OFC starts: it generates a throwaway test CA and a TLS key and certificate for `host.docker.internal` into `OFC_TEST_TLS_DIR` (default `/tmp/ofc-test-tls` on the runner, outside the repository; the CA's own key is deleted after signing). The OFC trusts that CA through `OFC_FETCH_CA_FILE`; the E2E tests serve the issuer JWKS over HTTPS from the runner on port `8443` with that key and sign reports with ES256 keys they generate themselves. Nothing of it is committed.

**Example environment (PROJ-11).** `deploy/compose.examples.yml` runs an OFC that holds the core worked examples of the specification (vendored in `vendor/off-specification/`), for the OVA's tests, demos and this repository's E2E checks. It reuses `db`, `s3`, `s3-bucket` and `migrate` of the test environment (no ports published), adds an issuer host that serves the example issuers' JWKS at their issuer URIs over HTTPS (network aliases `validator.example`, `geoqa.example`, `netqa.example`, `geodata.example`, `orbitview.example`, `frsl.example`, certificate of a throwaway test CA made by `deploy/test-tls.sh` at every start), a test gateway whose key is generated at start, and a one-off loader that signs the reports (RFC 6979, the pinned digests) and publishes everything through the API. Issuer host, gateway and loader are the module `off-catalogue-examples` (JDK only), compiled with `javac` in `eclipse-temurin:21-jdk-noble` when they start; nothing of them is in the image. The OFC is published on `OFC_EXAMPLES_PORT` (default `8080`). In CI, the `e2e` command of `.factory/setup.json` runs `deploy/examples/e2e.sh` after the E2E tests: the environment with the image built for the pull request, on port `8180` under its own compose project, the loader twice (the second time `OFC_LOADER_EXPECT=unchanged`) and the scenario checks `ExamplesE2EIT`. Its keys (the specification's published TEST-ONLY keys) and its gateway are for testing only; it must never hold real data. The vendored copy is updated only by a person with `scripts/examples/sync_examples.py <commit>`.

`delivery.yml` runs every check of `.factory/setup.json` on Java 21 (job "Checks, Image, Test-Umgebung", with the image and the test environment) and on Java 25 (job "Checks (Java 25)", `java_versions`); there is no other workflow with a JDK matrix (PROJ-2). For a change that touches only `docs/**`, `features/**` or `*.md` files in the repository root, the pipeline skips its checks and still reports success (`docs` in `.factory/setup.json`, since PROJ-17); `docs/operations.md` counts as code, because `EventCatalogueTest` reads it. The required checks (commit messages, secret scan) always run.

Server provisioning: none.

`staging` and `production` are not added to `.factory/delivery.json` in this project (no PROJ-4 or PROJ-5 platform specs here, see "Deviations").

## 2. Orchestration tier

- **Tier:** `compose` (required by the schema; only the CI test environment uses it).
- **Reason:** nothing is deployed from this project. The OFC is one image with PostgreSQL and an S3-compatible store, which fits `compose` in the combined deployment as well.
- **Target tier later:** decided by the combined deployment project.

No environment runs on the factory server, so no capacity calculation is needed.

## 3. State, backup and restore

**State** (`state` in `.factory/delivery.json`): none in this project (`[]`, backup disabled), because nothing runs here. The application has the following state, which **the combined deployment must back up**:

| Type | Name (proposed) | Content | Backup |
|---|---|---|---|
| postgres | `db` | bytes of reports, profiles and assertion definitions; artifact metadata, id ownership and publisher provenance (`sub`); statement and search indexes; issuer directory; equivocation, withdrawal and deletion records (tombstones); the Flyway schema history | yes. Point-in-time recovery recommended: losing up to a day means publishers must publish again, and reports from that window may be missing for evaluators until they do |
| object store (S3 bucket) | `ofc-artifacts` | evidence and the other artifact types (methods, schemas, schema bundles, codelists, configurations) under `sha256/<hex>`, write-once | yes. Bucket versioning and object lock in **governance** mode recommended (compliance mode would make legal deletion impossible); never a lifecycle expiry |
| volume | `ofc-blobs` | only when the filesystem blob store is used instead of S3 (development, single-host installs) | yes, if used |
| memory | – | JWKS caches (issuers, gateway) and a short cache of health results | no: rebuilt after a restart |
| temporary files | – | uploads in transit while their digest is computed and they are written to the blob store: local temporary files in the JVM's temporary directory (`java.io.tmpdir`, decided in PROJ-4), deleted after each upload whatever its outcome (stored, refused, aborted, failed); the file blob store also stages in `<OFC_BLOB_DIR>/tmp`. Worst case (PROJ-16): `OFC_UPLOAD_CONCURRENCY` × the largest `OFC_UPLOAD_MAX_BYTES_<TYPE>`, **256 MiB** with the defaults (4 × 64 MiB) | no: an interrupted upload is repeated by the publisher; the container needs a writable temporary directory with room for the worst case **outside the container's memory limit**: on disk (the image's `/tmp`, as in the test environment), or a `tmpfs` sized for it on top of the 512 MB (a `tmpfs` counts against the container's memory) |

Logs are not state of the OFC: they go to stdout and are collected by the combined deployment (section 5).

- **Consistency of database and bucket:** the OFC writes a blob before the database row that refers to it. Restore the bucket to the same point as the database or a later one; then every row finds its bytes, and the worst case is an unreferenced blob.
- **Retention:**
  - artifacts, reports and evidence are kept indefinitely, so that old decisions can be reproduced;
  - withdrawal hides an artifact from search; pinned retrieval keeps working;
  - deletion only for legal reasons, by an operator command (runbook below), leaving a tombstone (`410 Gone`).
- **Backup:** not applicable here (`backup.enabled: false`); the combined deployment backs up the state marked "yes" above.
- **Restore test:** not applicable here; owned by the combined deployment.
- **Restic repository:** not applicable here; owned by the combined deployment.
- **PITR:** recommended to the combined deployment (see the table).
- **Offline copy of `RESTIC_PASSWORD`:** not applicable here; the combined deployment names it.
- **Staging data:** not applicable here.

## 4. Health

Endpoints: `/livez`, `/readyz`, `/health` (only with `Authorization: Bearer <health token>`, read from `HEALTH_TOKEN_FILE`, never from an environment variable). Built by PROJ-3 (PROJ-2 provided a minimal `/livez` and `/readyz` for CI).

- `/livez`: 200 while the process runs; never checks a dependency.
- `/readyz`: 200 while `db` and `storage` are up, otherwise 503; the body is only `{"status":"up"}` or `{"status":"down"}`.
- `/health`: `status` (`up`, `degraded` = only a non-critical component down, HTTP 200; `down` = a critical component down, HTTP 503), `version` and `commit` (the image's `APP_VERSION` and `GIT_COMMIT`) and `checks`, an object keyed by component name with `status`, `critical` and `latencyMs` (up) or `error` (down). Without the token, with a wrong one or without a readable `HEALTH_TOKEN_FILE`: 401 with an empty body.
- Each component is checked with a time limit of 3 seconds (then `error: "timeout"`), all in parallel, so both endpoints answer within 5 seconds. A component has at most one check running at a time, and results are reused for 2 seconds, so many probes cause one check per component.
- A component that changes between up and down is logged once: `health.component_down` (warn, with name and error text) and `health.component_up`.

| Component | Critical | What is checked |
|---|---|---|
| `db` | yes | connection (`SELECT 1` with a time limit) and the newest Flyway migration in the image is applied |
| `storage` | yes | the blob store is reachable with the configured credentials and accepts writes, checked without leaving objects behind (compatible with object lock). Method (PROJ-3): a PUT to the key `sha256/` + 64 zeros with a `Content-MD5` that does not match the body and an `If-Match` on an ETag that does not exist; S3 checks credentials, bucket and write permission first and then refuses the upload (`BadDigest`, `PreconditionFailed` or `NoSuchKey`), which counts as up; nothing is stored. Any other answer is down. A bucket policy must allow `s3:PutObject` on `sha256/*`, as the OFC's writes need anyway. For the filesystem store: the object directory can be listed, a probe file in its `tmp/` folder can be written and read, and it can be hard-linked (or, without hard links, renamed) into `sha256/` under a name no digest can have, exactly as an upload stores an object; both files are deleted again |
| `gateway-jwks` | no | only with a gateway configured: the PROJ-5 cache holds a copy of the gateway's JWKS younger than its max age (`OFC_GATEWAY_JWKS_MAX_AGE`); no network call of its own |

Components that are not configured are not listed in `/health`. `/readyz` fails only on `db` and `storage`: without the gateway, writes fail but reads work, so the OFC stays ready.

**Dependencies that are not health components**, each with the reason:

| Dependency | Why it is not checked |
|---|---|
| issuer JWKS endpoints (report ingest, PROJ-7) | each publisher brings a different issuer; there is no fixed target to probe. A failed fetch fails only that ingest, with a retryable problem code |
| GHCR | release-time target of PROJ-14, not used by a running OFC |
| secret store | the OFC never talks to a secret store; it reads mounted files |
| Maven Central (`off-core` and the other libraries) | build time only; the image contains every library, a running OFC fetches nothing |

## 5. Observability and watchdog

- **Logs and host metrics:** not shipped from this project (no host). The application writes one JSON object per line (PROJ-13), so that Grafana Alloy and Loki in the combined deployment can collect and filter them without parsing text:
  - `ofc serve` writes to **stdout**; the `ofc` commands (`migrate`, `ownership reassign`, `publisher pseudonymise`, `version`) write the same lines to **stderr**, their stdout carries only their results;
  - every line has `ts` (RFC 3339, UTC, milliseconds), `level` and `event` (a stable dotted name, see the catalogue below); the event's fields are top-level members with their JSON types (numbers as numbers);
  - lines written while a request is handled have `requestId`; once a gateway token is accepted (writes, `GET /v1/publisher`), they also have `publisher` (the gateway `sub`);
  - an event caused by an exception has `error` (the exception class); only an unexpected error (an answer `500 INTERNAL_ERROR`, event `request.failed`) also has `stackTrace` with the full trace. Expected refusals (`4xx`, `503`) log their problem code (`code`) and no trace;
  - libraries (Jetty, Javalin, HikariCP, Flyway, the AWS SDK …) are logged only from `WARN`, as `event` `library.log` with `logger` and `message`;
  - never tokens, request bodies, key material, credentials or URL query strings; URLs are logged as scheme, host and path. the tests `RedactionTest` (requests) and `ServeRedactionTest` (`ofc serve` with its secret files) check this with known values;
  - the server writes through a queue that never blocks a request: if stdout blocks or is closed, lines are dropped, requests keep being answered.
- **Request ids:** an `X-Request-Id` of 1 to 128 characters from `[A-Za-z0-9._-]` (e.g. from the gateway) is taken over, otherwise the OFC generates one (a UUID). It is returned in `X-Request-Id` and is the `requestId` of every line of the request, so gateway and OFC logs can be matched.
- **Settings (PROJ-13):**
  - `OFC_LOG_LEVEL`: `ERROR`, `WARN`, `INFO` or `DEBUG`, default `INFO`; no line below it is written. Any other value makes `ofc serve` (and every other `ofc` command) exit with code `2`. `http.request` lines of reads are `DEBUG`, so they appear only with `OFC_LOG_LEVEL=DEBUG`;
  - `OFC_METRICS_ENABLED`: `true` opens the management port; any other value (default `false`) leaves it closed and the port is never touched;
  - `OFC_METRICS_PORT`: the management port, default `9464`, on all interfaces (`OFC_HOST`). A port in use stops the start with exit code `2` and names the port; a port equal to `PORT` also exits with `2`.
- **App metrics (`/metrics`):** Prometheus text format at `GET /metrics` on the management port, only with `OFC_METRICS_ENABLED=true`. The API port answers `404` for `/metrics`. **Requirement for the combined deployment: the management port is never routed through the gateway** and is reachable only for the deployment's own Prometheus/Alloy; it has no authentication of its own. `observability.metrics` in `.factory/delivery.json` stays `false` because nothing is deployed here.

**Metrics.** Every label value comes from a fixed set in the code (route templates, methods, statuses, problem codes, artifact types, results, query names) or the build; no label contains an id, digest, `sub`, publisher label, URL, host or issuer. An empty `code` means the answer had no problem code.

| Metric | Type | Labels | Meaning |
|---|---|---|---|
| `ofc_http_requests_total` | counter | `route` (route template, `unmatched` for no route), `method` (`GET`, `HEAD`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`, `TRACE`, `OTHER`), `status`, `code` (problem code or empty) | requests answered on the API port |
| `ofc_http_request_duration_seconds` | histogram | `route`, `method` | duration of those requests |
| `ofc_reports_ingested_total` | counter | `result` (`stored`, `unchanged`, `rejected`), `code` | `POST /v1/reports` |
| `ofc_report_equivocations_total` | counter | – | reports stored whose id and version already name other report bytes |
| `ofc_publications_total` | counter | `artifact_type` (`profile`, `definition`), `result` (`stored`, `unchanged`, `rejected`), `code` | `POST /v1/profiles`, `POST /v1/definitions` |
| `ofc_uploads_total` | counter | `artifact_type` (the upload types, `unknown` if refused before the type was read), `result` (`stored`, `id_added`, `unchanged`, `rejected`), `code` | `POST /v1/artifacts` |
| `ofc_upload_bytes_total` | counter | `artifact_type` | bytes received in uploads (complete and broken off) |
| `ofc_uploads_in_progress` | gauge | – | uploads in progress (at most `OFC_UPLOAD_CONCURRENCY`) |
| `ofc_jwks_fetches_total` | counter | `kind` (`gateway`, `issuer`), `result` (`success`, `failure`) | JWKS fetches |
| `ofc_issuer_jwks_cache_requests_total` | counter | `result` (`hit`, `miss`) | look-ups of an issuer key; a miss may fetch |
| `ofc_issuer_jwks_cache_entries` | gauge | – | issuers held in the issuer JWKS cache (at most 1,000) |
| `ofc_artifacts_stored_total` | counter | `artifact_type` (all artifact types, reports included) | new digests stored |
| `ofc_blob_store_operations_total` | counter | `operation` (`put`, `open`, `exists`, `delete`, `check`), `result` (`created`, `exists`, `found`, `not_found`, `success`, `failure`) | operations on the blob store (S3 or file) |
| `ofc_db_pool_connections` | gauge | `state` (`active`, `idle`, `pending`) | connections of the database pool; `pending` = threads waiting for one |
| `ofc_db_query_duration_seconds` | histogram | `query` (the name of a query constant such as `ArtifactQueries.FIND_BY_DIGEST`, `ReportSearch.search`, `IssuerDirectory.list`, or `other`) | duration of database statements |
| `jvm_*`, `process_*` | various | standard labels of the Prometheus Java client (e.g. memory `area`, `pool`, GC name) | the standard JVM and process metrics, including `process_resident_memory_bytes` |
| `ofc_build_info` | info (gauge, always `1`) | `version`, `commit` (the image's `APP_VERSION` and `GIT_COMMIT`) | the running build |

**Event catalogue.** Every event that `ofc serve` and the `ofc` commands log. The test `EventCatalogueTest` fails if the code logs an event this table does not list. Besides the fields below, every line has `ts`, `level` and `event`, and lines of a request have `requestId` and, after an accepted gateway token, `publisher`.

| Event | Level | Fields | When |
|---|---|---|---|
| `server.started` | INFO | `port`, `blobStore` (`s3`, `file`), `metricsPort` (only with metrics on) | `ofc serve` listens |
| `server.stopping` | INFO | – | `ofc serve` is stopped |
| `http.request` | DEBUG (reads: `GET`, `HEAD`, `POST /v1/reports/search`), INFO (writes: `POST /v1/reports`, `/v1/artifacts`, `/v1/definitions`, `/v1/profiles`, `PUT` and `DELETE /v1/artifacts/sha256/{hex}/withdrawal`) | `method`, `route` (route template, never the path or query string), `status`, `code` (when there is a problem code), `durationMs` | end of every request on the API port, also for a client that disconnected |
| `request.failed` | ERROR | `error`, `stackTrace` | an unexpected error, answered `500 INTERNAL_ERROR` |
| `library.log` | WARN, ERROR | `logger`, `message`, `error` (with an exception) | a log line of a library |
| `gateway.not_configured` | INFO | – | start without gateway settings: writes are off |
| `gateway.configured` | INFO | `issuer`, `jwks` (scheme, host and path) | start with a gateway |
| `gateway.jwks_fetched` | INFO | `url` (scheme, host and path), `keys` | the gateway JWKS was fetched |
| `gateway.jwks_fetch_failed` | WARN | `url`, `cause` | a gateway JWKS fetch failed |
| `gateway.jwks_refused` | WARN | `url`, `cause` | the gateway JWKS was not a valid JWKS |
| `gateway.token_rejected` | INFO | `check` (e.g. `missing`, `signature`, `expired`) | a gateway token was refused (`401`) |
| `gateway.label_invalid` | INFO | `claim` | the label claim held no valid label; never the value |
| `fetch.ca_file_loaded` | INFO | – | `OFC_FETCH_CA_FILE` was read |
| `health.token_loaded` | INFO | – | the health token was read |
| `health.token_env_refused` | ERROR | `cause` | `HEALTH_TOKEN` is set and ignored |
| `health.token_not_configured` | WARN | `cause` | no `HEALTH_TOKEN_FILE`: `/health` is closed |
| `health.token_unreadable` | WARN | `file` (the path), `error` or `cause` | the token file cannot be read or is empty |
| `health.component_up` | INFO | `component` | a component is up again |
| `health.component_down` | WARN | `component`, `critical`, `cause` | a component went down |
| `artifact.stored` | INFO | `digest`, `artifactType`, `size`, `location` (`database`, `s3`, `file`) | new bytes stored |
| `artifact.id_added` | INFO | `digest`, `artifactType` | held bytes got a new id |
| `artifact.store_refused` | INFO | `reason` | the store refused (id owned by another publisher, version taken, type mismatch …) |
| `blob.exists` | DEBUG | `digest` | the blob was already in the blob store |
| `artifact.uploaded` | INFO | `digest`, `artifactType`, `size`, `outcome` (`stored`, `id_added`, `unchanged`) | `POST /v1/artifacts` succeeded |
| `artifact.upload_rejected` | INFO | `code` | `POST /v1/artifacts` refused |
| `artifact.upload_aborted` | INFO | `artifactType`, `received` | an upload broke off |
| `upload.temporary_storage_failed` | ERROR | `error` | the temporary upload file could not be written |
| `artifact.download_aborted` | DEBUG | `digest` | the client went away during a download |
| `artifact.bytes_missing` | ERROR | `digest`, `error` | metadata without bytes in the blob store |
| `blob_store.unavailable` | ERROR (configuration problem), WARN | `error`, `cause` | the blob store cannot be used |
| `blob_store.read_failed` | WARN | `digest`, `error` | reading a blob failed after the headers were sent |
| `blob_store.close_failed` | WARN | `error` | closing the blob store at shutdown failed |
| `artifact.withdrawn` | INFO | `digest`, `artifactType` | a digest was withdrawn from search (PROJ-12); not logged when it already was |
| `artifact.reinstated` | INFO | `digest`, `artifactType` | a withdrawn digest was reinstated |
| `artifact.withdrawal_rejected` | INFO | `code` | `PUT /v1/artifacts/sha256/{hex}/withdrawal` refused |
| `artifact.reinstatement_rejected` | INFO | `code` | `DELETE /v1/artifacts/sha256/{hex}/withdrawal` refused |
| `artifact.deleted` | INFO | `digest`, `artifactType`, `deletedAt`, `reason` (the category) | `ofc artifact delete`: tombstone written, rows erased |
| `artifact.deletion_completed` | INFO | `digest`, `artifactType`, `deletedAt`, `reason` (of the first deletion) | `ofc artifact delete` for a digest already deleted: what was left is done |
| `artifact.deletion_incomplete` | ERROR | `digest`, `cause` | the blob store could not remove the bytes of a deleted digest (exit `3`; run the command again) |
| `artifact.deletion_lifted` | INFO | `digest` | `ofc artifact lift-deletion` |
| `definition.published` | INFO | `digest`, `outcome` (`stored`, `unchanged`) | `POST /v1/definitions` succeeded |
| `profile.published` | INFO | `digest`, `outcome` (`stored`, `unchanged`) | `POST /v1/profiles` succeeded |
| `publication.rejected` | INFO | `endpoint` (`definition`, `profile`), `code`, `violations` (list of codes, when there are any) | a publication was refused |
| `publication.aborted` | INFO | `received` | a publication broke off |
| `report.ingested` | INFO | `digest`, `issuer` (scheme, host and path), `outcome` (`stored`, `unchanged`) | `POST /v1/reports` succeeded |
| `report.rejected` | INFO | `code`, `violations` (list of codes, when there are any) | a report was refused |
| `report.equivocation` | INFO | `issuer`, `digests` (list) | a report's id and version already name other bytes |
| `jwks.fetched` | INFO | `issuer` (scheme, host and path), `keys` | an issuer JWKS was fetched |
| `jwks.fetch_failed` | WARN | `issuer`, `temporary`, `cause` | an issuer JWKS fetch failed |
| `index.backfilled` | INFO | `reports`, `profiles` | `ofc migrate` indexed documents stored before PROJ-8 |
| `ownership.reassigned` | INFO | `id` (one id) or `previousPublisher` (all ids of a `sub`), `ids`, `newPublisher` | `ofc ownership reassign` |
| `publisher.pseudonymised` | INFO | `pseudonym` (`null` if the `sub` occurs nowhere), `ids`, `provenance` | `ofc publisher pseudonymise`; never the erased `sub` |

- **Watchdog:** none in this project (`watchdog.provider: none`). Heartbeats and backup checks belong to the combined deployment.
- **GitHub Actions probe:** off.
- **External HTTP check:** none.

Instead, for this project:
- **CI failures on `main`** notify the maintainers through GitHub.
- **Dependabot alerts and security updates** for Maven, GitHub Actions and Docker; the image is scanned in CI (`image.scan`).
- **Security reports** through GitHub private vulnerability reporting (switched on by the human, section 11).

## 6. Secrets

No Infisical project in this project: nothing runs here. The secrets below are the **names the application reads**; the combined deployment provides them as mounted files.

| Name | Purpose |
|---|---|
| `HEALTH_TOKEN_FILE` | path of the file with the token for `/health` (a `HEALTH_TOKEN` environment variable is refused) |
| `OFC_DATABASE_PASSWORD_FILE` | path of the file with the PostgreSQL password |
| `OFC_S3_SECRET_ACCESS_KEY_FILE` | path of the file with the S3 secret access key |

A `HEALTH_TOKEN` environment variable is refused at startup (PROJ-3); the token is read only from the file named by `HEALTH_TOKEN_FILE`.

**Deletion credential (PROJ-12):** no new secret name. `ofc artifact delete` reads the same blob store settings as `ofc serve` (`OFC_BLOB_STORE`, `OFC_S3_…`). On S3 the operator runs it with a **stronger credential** in `OFC_S3_ACCESS_KEY_ID` and the file named by `OFC_S3_SECRET_ACCESS_KEY_FILE`: one that may list object versions, delete object versions and bypass governance-mode retention (`s3:ListBucketVersions`, `s3:DeleteObjectVersion`, `s3:BypassGovernanceRetention` on the bucket). That credential is **never given to `ofc serve`**; the serving credential keeps only reading and writing objects (runbook "Legal deletion").

Configuration, not secret (names proposed here, final names and the limits are set by the specs):
- HTTP and JVM (final since PROJ-2): `PORT` (default `8080`, all interfaces), `JAVA_OPTS` (default `-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError`);
- database (final since PROJ-2): `OFC_DATABASE_URL` (JDBC URL without credentials, e.g. `jdbc:postgresql://db:5432/ofc`), `OFC_DATABASE_USER`, and the secret file `OFC_DATABASE_PASSWORD_FILE` (one trailing line break is ignored);
- blob store (final since PROJ-4): `OFC_BLOB_STORE` (`s3` or `file`, required by `ofc serve`), `OFC_S3_ENDPOINT` (empty for AWS), `OFC_S3_REGION` (default `us-east-1`), `OFC_S3_BUCKET`, `OFC_S3_ACCESS_KEY_ID`, `OFC_S3_PATH_STYLE` (default `false`), the secret file `OFC_S3_SECRET_ACCESS_KEY_FILE` (read at start, one trailing line break ignored), `OFC_BLOB_DIR` (file store only); the S3 client is created on first use with 2 s to connect and 10 s per read;
- gateway (final since PROJ-5): `OFC_GATEWAY_ISSUER`, `OFC_GATEWAY_AUDIENCE`, `OFC_GATEWAY_JWKS_URL` (all three or none; without them every authenticated endpoint answers `503` and reads work; `https`, or `http` only for a host on `OFC_FETCH_ALLOWED_HOSTS`), `OFC_GATEWAY_ROLE_CLAIM` (default `roles`), `OFC_GATEWAY_ROLE_VALUE` (default `ofc:publish`), `OFC_GATEWAY_PUBLISHER_LABEL_CLAIM` (optional; no labels without it), `OFC_GATEWAY_JWKS_MAX_AGE` (default `1h`; durations as `30s`, `5m`, `1h` or ISO-8601 `PT1H`). The gateway JWKS is fetched in the background at start, refetched every 5 minutes (after 30 seconds when a fetch failed) and once per unknown `kid`, at most every 30 seconds;
- `OFC_PUBLIC_BASE_URL` (final since PROJ-4): absolute http(s) URL for `Location`, `href` and `next`; root-relative links without it; since PROJ-15 also the links of the pages and the URLs of the DCAT view (relative to `/dcat` without it);
- operator details (final since PROJ-15), all optional, each shown in the page footer only when set; name, URL and e-mail also as the DCAT catalog's `dct:publisher` and `dcat:contactPoint`; an invalid value makes `ofc serve` exit with code `2` and name the setting:
  - `OFC_OPERATOR_NAME`: the operator of the deployment, 1 to 200 characters without control characters;
  - `OFC_OPERATOR_URL`, `OFC_LEGAL_NOTICE_URL`, `OFC_PRIVACY_URL`: absolute `http` or `https` URLs (web site, legal notice, privacy statement);
  - `OFC_CONTACT_EMAIL`: a plain e-mail address such as `contact@example.org`, shown as a `mailto:` link;
- JWKS fetching (Section 13, final since PROJ-5): `OFC_FETCH_ALLOWED_HOSTS` (comma-separated host names or IP literals, compared case-insensitively: they may resolve to private addresses and serve the gateway JWKS over plain `http`), `OFC_FETCH_MAX_BYTES` (default `65536`), `OFC_FETCH_TIMEOUT` (default `5s`, for the whole fetch including at most 3 redirects), `OFC_FETCH_CA_FILE` (final since PROJ-7, optional: a PEM file with CA certificates trusted for all JWKS fetches in addition to the JDK's trust store, e.g. a company CA of an internal issuer; public certificates only: a file that cannot be read, contains no certificate or contains private key material makes `ofc serve` exit with code `2`);
- issuer JWKS (report ingest, final since PROJ-7, fixed limits, not configurable): the issuer URI of a report is fetched over HTTPS only (plain HTTP never, also not for allowlisted hosts) as `application/jwk-set+json` or `application/json`; only the EC P-256 key with the exact `kid` is used. The parsed keys are cached per issuer for **10 minutes**, for at most **1,000 issuers** (the least recently used one is dropped); an unknown `kid` causes one refetch; an issuer is fetched **at most once every 30 seconds**, and within that time the last result applies. Memory: only public keys, a few KiB per issuer; issuer URIs longer than 2048 characters are neither fetched nor cached (`422`). A permanent failure (no usable JWKS) answers `422 ISSUER_JWKS_UNUSABLE`, a temporary one (time limit, connection, DNS or TLS failure, `5xx`, `429`) `503 ISSUER_JWKS_UNAVAILABLE` with `Retry-After`; both are logged as `jwks.fetch_failed` with the issuer's scheme, host and path;
- uploads (final since PROJ-16), all read at start; an invalid value makes `ofc serve` exit with code `2` and name the setting:
  - `OFC_UPLOAD_MAX_BYTES_<TYPE>`: size limit of one upload in bytes, a positive whole number; defaults `…_EVIDENCE` 16777216 (16 MiB), `…_SCHEMA_BUNDLE` 67108864 (64 MiB), `…_CODELIST` 16777216 (16 MiB), `…_METHOD` 4194304 (4 MiB), `…_SCHEMA` 4194304 (4 MiB), `…_CONFIGURATION` 1048576 (1 MiB);
  - `OFC_UPLOAD_MEDIA_TYPES_<TYPE>`: comma-separated `type/subtype` entries without parameters, never empty; a setting replaces the default list of its type (lists in `openapi.yaml`, `POST /v1/artifacts`). `text/html`, `application/xhtml+xml`, `image/svg+xml`, `text/javascript`, `application/javascript` and `application/ecmascript` are refused for every type and not allowed in a list;
  - `OFC_UPLOAD_CONCURRENCY`: uploads in progress at once, 1 to 1024, default `4`; a further upload is answered `503 TOO_MANY_UPLOADS` with `Retry-After`;
  - `<TYPE>` is `EVIDENCE`, `SCHEMA_BUNDLE`, `CODELIST`, `METHOD`, `SCHEMA` or `CONFIGURATION`;
  - worst-case temporary space: concurrency × the largest size limit, 256 MiB by default (section 3); an upload that sends no bytes for 30 seconds is aborted.

**Dependency on Infisical:** none in this project. The combined deployment decides how it provides the files and variables above.

**Release (PROJ-14, PROJ-17):** the image is pushed to GHCR with the workflow's `GITHUB_TOKEN`, and the attestations use GitHub's OIDC token of the run; no signing or registry secrets. Optional: `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` of a GitHub App, as organisation or repository secrets (not in the environment `release`), so that the next-snapshot pull request starts its checks (section 10, runbook "Release"). Test keys and test tokens are generated at test time and never committed: the secret scan in `factory-verify` and CI blocks private keys, JWS and tokens in the repository.

## 7. Feature flags

- **OpenFeature + flagd:** not set up (`flags.enabled: false`). Optional behaviour (gateway, blob store type, metrics) is configuration, not feature flags.
- **File:** not applicable (no `flags/flags.json`).

## 8. Additional requirements

| Requirement | Decision |
|---|---|
| Data protection (GDPR) | the personal data is the gateway `sub`, stored privately as publisher provenance, and an optional publisher label from a gateway claim, public under the deployment's publisher terms (PROJ-5); uploads are not inspected; the deployment's publisher terms say evidence must not contain personal data; all stored evidence is public in v1; no request bodies in logs |
| Untrusted input (Section 13) | strict parsing through off-core; size limits per artifact type and a media-type allowlist per type for uploads, active content (HTML, XHTML, SVG, JavaScript) always refused, no compressed uploads, at most `OFC_UPLOAD_CONCURRENCY` uploads at once (PROJ-16); profiles and definitions (PROJ-6) at most 1 MiB, held in memory while off-core reads them (strict JSON, `parameterSchema` compiled without external `$ref`), refused before the body is read without a publisher token; uploaded bytes are opaque: never unpacked, executed or rendered as HTML, served with the sandbox headers of PROJ-4 |
| Outgoing network (Section 13) | JWKS fetching (issuers and gateway): HTTPS only (except plain HTTP for the gateway JWKS from a host on the allowlist, PROJ-5), resolved addresses checked, private, loopback and link-local addresses blocked unless allowlisted, redirect, size and time limits. Requirement for the combined deployment: if the gateway's JWKS URL is on a private network, its host goes on the allowlist (configuration, section 6); the OFC itself needs **outgoing HTTPS (port 443, or the port of the issuer URI) to every issuer host** whose reports are published, usually on the internet; without it every new report is answered `503 ISSUER_JWKS_UNAVAILABLE` (PROJ-7). Internal issuers on private addresses go on `OFC_FETCH_ALLOWED_HOSTS`, their CA into `OFC_FETCH_CA_FILE` |
| Personal data in logs | write events carry the gateway `sub` as `publisher`; the log retention of the combined deployment (Loki) applies; no other personal data is logged |
| Erasure requests for publisher provenance (GDPR Art. 17) | decided in PROJ-5: `sub` and label are kept as long as the artifacts, on the basis of legitimate interest (ownership and provenance depend on them). On request an operator pseudonymises the `sub` (`ofc publisher pseudonymise`, runbook "Erasure of publisher provenance"): every recorded occurrence becomes one random pseudonym `erased:<uuid>`, every label recorded by that `sub` is removed, the artifacts stay. Log lines already collected are not changed; the log retention of the combined deployment applies |
| Byte fidelity and immutability (Sections 4.3, 12) | bytes stored and served exactly as received; digests over the received bytes; write-once storage; a new version or digest never replaces an old one |
| Pages and DCAT view (PROJ-15) | public, read-only, no login, no cookies, no JavaScript; `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin`. URLs: `/`, `/profiles`, `/profiles/<hex>`, `/definitions`, `/definitions/<hex>`, `/issuers`, `/issuers/entry?issuer=<uri>`, `/reports`, `/reports/<hex>`, `/digests/<hex>`, `/static/…` and `/dcat` (DCAT 3, JSON-LD or Turtle); the list of what each shows is in `docs/design-system.md`. The pages use only the queries of the API endpoints they show and hold at most one page of items; the operator e-mail, when set, is public |
| No trust authority (Section 12) | no API field, header, log event or page says or implies validity, trust or fitness; search returns candidates, including negative reports |
| Authentication | no login in the OFC; gateway-signed JWT plus one role claim for writes; without a gateway the write endpoints are off; reads are public |
| Id ownership | the first publisher (`sub`) of an artifact id owns it, per exact id; report ids and evidence have no owner; an id keeps the artifact type of its first publication; reassignment is an operator command (runbook "Ownership reassignment") |
| Requirements on the gateway (PROJ-5) | the combined deployment's gateway must: (1) issue a `sub` that is unique and stable across identity providers (a changed `sub` is a new publisher that owns nothing; moves need `ofc ownership reassign --from`); (2) send the publisher label only in a claim that the publisher terms declare public, because the OFC shows it in public responses (`publisherLabel`); (3) sign with `ES256` (P-256) or `RS256` (at least 2048 bits) with a `kid`, and set `iss`, `aud`, `exp` and `sub`; (4) if its JWKS URL is on a private network (or plain `http`), have that host on `OFC_FETCH_ALLOWED_HOSTS` |
| Retention | indefinite; withdrawal hides from search; legal deletion by operator command with a tombstone |
| Legal deletion | operator command (PROJ-12, runbook below): bytes removed from PostgreSQL and every object version from the bucket, a tombstone kept (`410 Gone`), the deletion logged. Copies in backups disappear only when the backups expire: the combined deployment documents its backup retention so that a deletion is complete within it, and object lock stays in governance mode (section 3) |
| Data location | EU: a requirement for the combined deployment (PostgreSQL and bucket in the EU) |
| Availability target | none of our own; decided by the combined deployment |
| Scale and performance | designed for 1 million reports; p95 budgets: 50 ms snapshot-binding search, 200 ms requirements search, 20 ms pinned retrieval, 200 ms ingest with cached JWKS; no sequential scan on the catalogue tables. Checked by the performance run (PROJ-10, runbook "Performance run") in every release, under the PostgreSQL settings and runner resources below |
| PostgreSQL settings (PROJ-10, recommended minimum for the combined deployment) | `shared_buffers = 1GB`, `effective_cache_size = 3GB`, `work_mem = 16MB`, `maintenance_work_mem = 256MB`, `random_page_cost = 1.1` (SSD storage), `effective_io_concurrency = 200`, `max_connections = 100`; PostgreSQL with at least 2 GB of memory of its own plus room for the operating system's page cache, on SSD storage. 1 million reports take about 20 GB in PostgreSQL. The budgets above hold under these settings on a standard GitHub-hosted runner (Linux, 4 CPUs, 16 GB memory, SSD), the conditions of the performance run (`deploy/compose.perf.yml`); the OFC itself runs there with its 512 MB limit |
| Memory | 512 MB container limit for E2E and performance tests; idle RSS ≤ 256 MB after start and again 2 minutes after load (PROJ-10); lazy initialisation and bounded caches only. The image starts the JVM with `-XX:+UseG1GC -XX:G1PeriodicGCInterval=30000 -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30` (a collection every 30 s when idle returns unused heap to the system; without them the RSS stayed near 300 MB after load) and `MALLOC_ARENA_MAX=2`; overriding `JAVA_OPTS` drops these settings, so keep them in an override |
| Abuse controls | size limits and media types in the OFC; rate limiting at the gateway |

## 9. Deviations from the convention

| What | Instead of the convention | Reason | Date |
|---|---|---|---|
| Environments | only `test`; no staging or production | the OFC is deployed only as part of the combined OFE + OFC + OVA setup, which has its own project | 2026-12-06 |
| Platform specs | only PROJ-1 to PROJ-3; deploy staging, production approval, backup and observability/watchdog skipped | they belong to the environment, i.e. the combined deployment project; the application side of observability is the product feature PROJ-13 | 2026-12-06 |
| State and backup | `state: []`, backup disabled, although the application has state | nothing runs here; the state to back up is documented in section 3 for the deployment project | 2026-12-06 |
| Health check order | PROJ-3 after PROJ-5 | its components (database, blob store, gateway) only exist then; PROJ-2 brings the minimal endpoints CI needs | 2026-12-06 |
| Authentication | no login in the app; gateway-signed JWT | auth, OIDC and roles live in a shared gateway of the combined deployment, as for the OFE | 2026-12-06 |
| Secrets | no Infisical project; secrets as mounted files (`…_FILE`, including `HEALTH_TOKEN_FILE` instead of `HEALTH_TOKEN`) and `OFC_DATABASE_URL` without credentials instead of `DATABASE_URL` (`postgres` stack pack) | nothing runs here; mounted files keep secrets out of environment variables, as in off-engine | 2026-12-06 |
| Observability and watchdog | `observability.enabled: false`, `watchdog.provider: none` | no host and no environment here; the application side (JSON logs, `/metrics`) is PROJ-13 | 2026-12-06 |
| `/health` components | only configured components appear in `/health` | `gateway-jwks` exists only with a gateway; listing it as down when it is not used would be wrong | 2026-12-06 |
| Factory tests | embedded PostgreSQL instead of PGlite (`postgres` stack pack) | Java stack; the job container has no Docker daemon | 2026-12-06 |
| factory-pipelines version | `v0.4.2` instead of `v0.1.0` in the caller workflows (`delivery.yml`, `release.yml`) and the `delivery-config` and `release-config` checks | Java support (JDK from `.java-version`) exists only from v0.3.1; v0.3.2 fixes projects in the repository root; v0.4.0 brings the release component (PROJ-17) and skips the delivery checks for documentation-only changes (`docs` in `.factory/setup.json`); v0.4.2 fixes the release component (the GitHub App secrets go by name, the attestation commands in the release notes name the signing repository). off-engine made the same changes up to v0.3.2 | 2026-12-08, v0.4.2 2026-12-10 |
| MinIO image in the test environment | `cgr.dev/chainguard/minio` (`latest-dev`, pinned by digest) instead of `minio/minio` | MinIO no longer publishes community images on Docker Hub or Quay; Chainguard builds MinIO from source. Dependabot does not read compose files, so the digest is bumped by hand (PROJ-2) | 2026-12-06 |

## 10. Runbooks

- **Release (PROJ-14, PROJ-17):** one version pull request, one tag, one approval. `.github/workflows/release.yml` calls the release component of factory-pipelines v0.4.2 with its configuration `.factory/release.json`: its build stage, then this project's performance gate, then its publish stage. The component builds once, tests what it built and publishes exactly that, never without approval. Its flow, modes and recovery are described in [`java-release/README.md`](https://github.com/thorsten-reitz/factory-pipelines/blob/v0.4.2/java-release/README.md) (German); this runbook names what is specific to the OFC.
  - **What a release publishes:** the image `ghcr.io/open-fitness-framework/off-catalogue` (`linux/amd64`) with the tags `X.Y.Z` (never moved) and `X.Y` (the highest released patch of that line; a later patch of an older line, e.g. `0.1.4` after `0.2.0`, moves only `0.1`), never `latest`; the OCI labels `version`, `revision` (the tagged commit), `source`, `licenses`, `title`, `description`; build-provenance and SBOM attestations for the image and for the runnable JAR; the GitHub Release `vX.Y.Z` ("off-catalogue X.Y.Z") with the `CHANGELOG.md` section as notes plus the image reference with digest, the scan result and the verification commands, and the files `ofc-X.Y.Z.jar`, its SBOM `ofc-X.Y.Z.cdx.json`, the image SBOM `off-catalogue-X.Y.Z-image.spdx.json` and `SHA256SUMS` over them. Nothing goes to Maven Central.
  - **What the OFC adds to the component's checks:** the component checks the version in every POM and in the JARs of `off-catalogue-core`, `off-catalogue-server` and `off-catalogue-e2e`, that `ofc version` of `ofc.jar` prints `ofc X.Y.Z`, `./mvnw -B verify` on Java 21 and 25, a byte-identical second build of all modules and the labels `version`, `revision` and `source`, and it scans the image (a critical vulnerability with a fix stops the run). The image test is this project's `scripts/release/test-image`: the labels `title`, `description` and `licenses`, `ofc version` in the image, `deploy/compose.test.yml` with exactly that image, `/health` with version and commit, and the E2E tests against it. Then the **performance gate** (runbook "Performance run") measures exactly that image; a failure publishes nothing.
  - **1. Prepare (pull request):** on a branch, run `scripts/release/prepare X.Y.Z` (bash with `curl`, `tar` and Python 3.10 or later; on Windows in Git Bash). It fetches the component at the version `release.yml` calls; the entries under `## [Unreleased]` in `CHANGELOG.md` become `## [X.Y.Z] - <today>` (an existing `## [X.Y.Z]` only gets the date), every POM gets `X.Y.Z` and `project.build.outputTimestamp` the date. It fails without changing anything if the version is not `MAJOR.MINOR.PATCH` or there is nothing to release. Commit, open a pull request (its release dry run starts because the POMs change), merge it after its checks.
  - **2. Tag:** `git tag vX.Y.Z <merged commit on main> && git push origin vX.Y.Z`. A tag of another form, a commit not on `main`, or a version that is already released (GitHub Release or image tag) fails in the first job, before anything is built.
  - **3. Approve:** once the build stage and the performance gate have passed, the publish job waits: Actions → the run → "Review deployments" → `release` → approve. Look at the performance summary first if a shape is marked "over budget". The first job stops the run if the environment `release` is missing or has no required reviewer, and warns if no tag ruleset without bypass protects `v*` tags.
  - **4. Publish (automatic after approval):** a preflight checks registry and GitHub App access before anything goes out; then the tested image archive is pushed by digest (no rebuild), `X.Y` follows if it is the highest patch, the attestations are created, then the GitHub Release.
  - **5. Next snapshot:** the publish stage opens `release/next-snapshot-X.Y.Z` (all POMs to `X.Y.(Z+1)-SNAPSHOT`, an empty `## [Unreleased]`). With the GitHub App secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` (organisation or repository secrets, section 11) its checks start on their own: merge it when they are green. Without them it is opened with the workflow token, whose pull requests start no workflows: **close and reopen it** to start the checks (the pull request says so). That fallback needs "Allow GitHub Actions to create and approve pull requests" (Settings → Actions → General).
  - **Rehearsal before the next real release:** after a change to the release setup (such as PROJ-17), tag a commit on `main` with the next version and `-rc.N`, e.g. `git tag v0.1.2-rc.1 <commit> && git push origin v0.1.2-rc.1`, and approve it. It runs the same checks, image test and performance gate with version `0.1.2-rc.1`; after the approval the image goes only to `ghcr.io/open-fitness-framework/off-catalogue-rehearsal:0.1.2-rc.1` (no `X.Y` tag), the GitHub Release `v0.1.2-rc.1` is a pre-release marked as a rehearsal, and the next-snapshot change is shown in the summary but not pushed. It proves the environment, the GHCR rights, the attestations, the GitHub Release and the GitHub App before a real version depends on them. The rehearsal image and pre-release stay (the rehearsal package stays private). A failed rehearsal: fix on `main`, tag `-rc.N+1`.
  - **Dry run:** Actions → release → "Run workflow" with `dry-run` on (default) and optionally a version; pull requests that change `release.yml`, `.factory/release.json`, `scripts/release/`, the `Dockerfile`, `.dockerignore`, the image launcher, a `pom.xml` or `.mvn/` start one too (a change to `CHANGELOG.md` alone does not). The build stage runs without the checks only a tag needs; a manual dry run also runs the performance gate, a pull request's does not. Without a version it uses the POM version without `-SNAPSHOT`, and a missing `CHANGELOG.md` section is only a warning (the notes preview uses `## [Unreleased]`). The run keeps the artifacts `release-X.Y.Z-files` (JAR, SBOM) and `release-X.Y.Z-image` (`image-oci.tar`, `digest`, image SBOM, scan report) for 14 days and shows the release files and notes in its summary; nothing is pushed, attested or released. To try the image locally: `skopeo copy oci-archive:image-oci.tar:image docker-daemon:off-catalogue:X.Y.Z`.
  - **When something fails:** before the approval (checks, image test, scan, performance gate) nothing is published: fix it on `main`, prepare the next patch version and tag it (after a cold-start budget miss, first "Re-run failed jobs" as in the runbook "Performance run"). After the approval: **"Re-run failed jobs"** on the same run while its artifacts exist (7 days), and approve again. Every step recognises what is already published: an image tag with the tested digest is skipped (with another digest the run stops), an existing GitHub Release is skipped and a draft left by a failed attempt is replaced. Never "Re-run all jobs" (it builds an image with another digest, and the first job stops because the version is partly published) and never a new tag for the same version. If the artifacts have expired, or the fault is in the component, release the next patch version.
  - **Never:** move or delete a version tag (git tag `vX.Y.Z` or image tag `X.Y.Z`), or push images to GHCR by hand. A wrong release is fixed by the next patch release.
  - **First release only:** after it, make the package `off-catalogue` public (organisation → Packages → off-catalogue → Package settings → Change visibility), because the organisation's default is private and the combined deployment pulls without credentials.
- **Performance run (PROJ-10):** checks the OFC at 1 million reports: query plans, the four p95 budgets of the PRD, the 512 MB limit under load and the idle memory. The run is project code (`off-catalogue-e2e`, `PerformanceRunIT`); on GitHub and locally it does the same.
  - **When it runs:** in every release, rehearsal and manually started dry run of `release.yml`, with exactly the image that will be published, before the approval; if it fails, nothing is published. By hand on any branch. **Never** on pull requests (also not in the dry run a pull request starts) and not on a schedule: the per-feature `EXPLAIN` tests on 100,000 rows stay the guard in every build.
  - **What it gates:** the run fails if (1) any statement the OFC runs during the measurements and the concurrent phase reads a catalogue table (report, statement, profile, issuer, artifact, ownership, withdrawal or tombstone tables) with a sequential scan; the summary names the statement with its parameters and plan; (2) a budgeted shape's p95 is more than twice its budget (between one and two times it passes, marked "over budget": look at it before approving a release); (3) the 16-client phase gets a `5xx`, a request without answer, or the OFC container is killed or restarted; (4) the RSS of the OFC is above 256 MB 60 s after start or 2 min after load; (5) the seeded rows differ from what the API stores (AC-5), a search shape returns items in fewer than 90 % of its requests, a request answers an unexpected status, seeding takes longer than 25 minutes, or bringing the database to rest (AC-21) takes longer than 10 minutes.
  - **On GitHub, on a branch:** Actions → `performance` → "Run workflow" → choose the branch → "Run workflow". It builds the image from that branch. The table is the run's summary; `summary.json` (and `summary.md`) are kept as the artifact `performance-<run id>-<attempt>` for 90 days. It takes about 45 minutes. A workflow started by hand runs only once `performance.yml` is on `main`.
  - **Locally (Docker, also Docker Desktop on Windows and macOS):** in a working copy with JDK 21, `./mvnw -B -Pperformance -pl off-catalogue-e2e -am -DskipTests verify` (Windows: `mvnw.cmd`). It builds the image from the working copy, starts `deploy/compose.test.yml` with `deploy/compose.perf.yml` (project `ofc-perf`, ports 8080, 5432, 9000, 9464 and, for the test gateway and issuer on the machine, 8099 and 8443 must be free), runs the same data set, plan gate, measurements and memory checks with the same rules, and writes `off-catalogue-e2e/target/perf/summary.md` and `summary.json`; afterwards it removes the test environment (`PERF_KEEP_ENVIRONMENT=true` keeps it). **Minimum resources for Docker:** 4 CPUs, 8 GB memory and 40 GB free disk (Docker Desktop: Settings → Resources); with less, or without a running Docker engine, the run stops before seeding and says what is missing. A local summary is marked as local with the machine's CPUs and memory: its latencies are not the budget check of the PRD, which only a run on a GitHub-hosted runner makes; plans, errors and memory count the same.
  - **The data set:** generated at run time from a fixed seed (the same seed gives the same bytes, keys and signatures included; nothing is committed): 1,000,000 reports with 10 statements each, an equivocating variant for 1 % of the report ids, 1,000 issuers (one with 20 % of the reports), 100,000 snapshots of 20,000 assets with about 10 reports each plus one snapshot with 10,000 reports, 500 definitions, 1,000 profiles with 50 requirements; a tenth of the reports and profiles withdrawn, 5,000 reports legally deleted (tombstones). It is written with `COPY` for the schema of the branch (keys and indexes are recreated from the database's own definitions). A change to what ingest, publication, withdrawal or deletion store must be followed in the seeder (`off-catalogue-e2e/.../perf/Seeder.java`); the AC-5 step fails until it is.
  - **The database at rest (AC-21):** after seeding and before the measurements, the run vacuums and analyses every seeded table, waits until no autovacuum worker runs, writes the load to disk with a checkpoint and reads every seeded table, its TOAST table and their indexes into memory once (`pg_prewarm`, largest first, so that indexes and small tables stay in memory when not everything fits). It takes a few minutes and fails the run after 10. The summary shows each part's time and how much was read, next to the machine's memory. Without it, the searches measured first waited for disk reads while PostgreSQL was still writing the 10 GB load; two of seven runs failed `assetId` that way and passed on a re-run. This is test setup only: a catalogue in service is not seeded in bulk right before its traffic, and nothing of it is in the image.
  - **A budget missed by a cold start:** if a run still fails a budget while its median stays normal and only the slow tail grows (p99 several times p95), use "Re-run failed jobs" on the same run (a release keeps its version); if it fails again, look at the plans and the query.
  - **A failed plan:** add an index or change the query (with an `EXPLAIN` test on 100,000 rows), then run the workflow on the branch again.
- **Migrations:** run `ofc migrate` from the new image before switching `ofc serve` to it. Migrations follow expand/contract, so the previous image keeps working against the migrated database. Since PROJ-8, `ofc migrate` also writes the search index for reports and profiles stored before it (in pages of 500, idempotent, logged as `index.backfilled` with `reports` and `profiles`); on a large catalogue the first run after the upgrade takes correspondingly longer. If a stored document can no longer be read, the run stops with an error naming its digest.
- **Legal deletion (PROJ-12):** for a legal reason only (deletion is not a publisher action; publishers withdraw, which only hides from search). Run from the image with the database and blob store settings:
  - `ofc artifact delete --digest <hex> --reason <category>`, with a category of `personal-data`, `copyright`, `illegal-content`, `court-order` or `other`. Keep the request, the legal ground and the printed output in the deployment's own records; the OFC keeps only the category.
  - **Credential:** for S3, set `OFC_S3_ACCESS_KEY_ID` and `OFC_S3_SECRET_ACCESS_KEY_FILE` to the deletion credential (may list and delete object versions and bypass governance-mode retention, section 6). Never give that credential to `ofc serve`. With the serving credential, the bytes stay in the bucket and the command exits `3` (see below).
  - **What it does:** in one database transaction it writes a tombstone (digest, artifact type, deletion time, category) and removes every row of the digest: the bytes of reports, profiles and definitions, ids and versions held by it, provenance, withdrawal, search index rows, the report row (the issuer directory and the equivocation flag of the remaining variants are recalculated; an issuer without reports disappears). Then it removes the bytes of the other types from the blob store: in S3 every object version and delete marker of the key, in the filesystem store the file. It prints `Digest:`, `Artifact type:`, `Deleted at:`, `Reason:` and logs `artifact.deleted` with them.
  - **What remains:** the tombstone, and the ownership of an owned id (the id keeps its owner; only the owner may store under it again). A report id with no digest left is removed. Afterwards every read of the digest answers `410 ARTIFACT_DELETED` with `deletedAt` and `reason`, and every store of the same bytes `409 ARTIFACT_DELETED`, whatever id or type it names.
  - **Where copies remain:** PostgreSQL removes deleted rows physically with its vacuum (autovacuum; run `VACUUM` on `artifact` and the report tables if it must happen at once). Copies in backups and PITR archives and in collected logs disappear only with the deployment's retention, which it documents so that a deletion is complete within it (section 8).
  - **Exit codes:** `0` deleted, or already deleted (then it says so, completes what was left and keeps the first time and category); `2` nothing changed: missing or unknown category, malformed digest, a digest the OFC neither holds nor has deleted (reason on stderr); `3` the tombstone is in place and the digest is no longer served, but the blob store could not remove the bytes (`artifact.deletion_incomplete` in the log, e.g. a credential without the bypass right): fix the cause and **run the same command again**; it logs `artifact.deletion_completed`.
  - **Rare race:** an upload of the same bytes that passed its tombstone check just before the deletion can leave its object in the bucket without any reference; running the command again removes it. A second run is harmless in any case.
- **Lifting a legal deletion (PROJ-12):** when the legal reason ends (e.g. a court order is lifted): `ofc artifact lift-deletion --digest <hex>`, database settings only. It removes the tombstone, logs `artifact.deletion_lifted`, prints `Deletion lifted: <hex>` and exits `0`; from then on the digest answers `404` until its bytes are published again through the normal endpoints with all their checks (an owned id stays with its owner). Nothing is restored from backups. For a digest that is not deleted or a malformed digest it changes nothing and exits `2`.
- **Ownership reassignment (PROJ-5):** for ownership disputes, identity-provider moves and ids stored before PROJ-5 (which have no owner). Run from the image with the database settings only, like `ofc migrate`:
  - one id: `ofc ownership reassign --id <id> --to <new-sub>`;
  - every id of a publisher (e.g. after an identity-provider move): `ofc ownership reassign --from <old-sub> --to <new-sub>`.
  The command prints `Ids changed: <n>`, logs `ownership.reassigned` and exits `0`; afterwards only the new owner may add digests under those ids. It changes nothing and exits `2` (reason on stderr) for neither or both of `--id`/`--from`, an empty `--to` or one starting with `erased:`, an id the OFC does not hold, or a report id. Reassigning to the current owner changes nothing and says so. One transaction: everything or nothing.
- **Erasure of publisher provenance (PROJ-5):** on a GDPR erasure request for a publisher's `sub`: `ofc publisher pseudonymise --sub <sub>`. Every recorded occurrence of the `sub` (owner of ids, provenance of digests and of id + digest pairs) is replaced by one new pseudonym `erased:<uuid>`, and every label recorded by it is removed. The command prints the pseudonym and the number of records changed, logs `publisher.pseudonymised` with the pseudonym and the counts (never the erased `sub`), and exits `0`; for a `sub` that occurs nowhere it changes nothing and says so. The artifacts stay. The ids stay with the pseudonym: no token can carry an `erased:` sub, so nobody can add versions until an operator reassigns them. If the same `sub` comes back, it is a publisher that owns nothing. Keep the request and the printed pseudonym in the deployment's own records; log lines already collected are covered by the log retention.
- **Deploy, rollback, restore, recovery on a new host, incident:** in the combined deployment project.

## 11. One-time steps (human)

- [x] GitHub Actions allowed, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [x] GitHub Packages (GHCR) not blocked for the repository or organization
- [x] Dependabot alerts and security updates on (Settings → Code security)
- [x] Private vulnerability reporting on (Settings → Code security)
- [x] Before the first release (PROJ-14): environment `release` with the maintainer as required reviewer, deployment branches and tags limited to tags `v*` (Settings → Environments); "Allow GitHub Actions to create and approve pull requests" on (Settings → Actions → General) for the next-snapshot pull request
- [x] After the first release (PROJ-14): package `off-catalogue` public (organisation → Packages → Package settings)
- [x] Before the next release (PROJ-17): tag ruleset for `refs/tags/v*` with "Restrict updates" and "Restrict deletions" and no bypass (Settings → Rules → Rulesets); the release's first job warns without it. Done as the ruleset "Release tags" (2026-12-08); the organisation's "[tf] Prevent tag deletion" stays beside it with its admin bypass, and rulesets stack, so `v*` tags have no exception
- [x] Optional (PROJ-17): a GitHub App of the organisation with `contents: write` and `pull-requests: write`, installed for this repository, with `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` as organisation or repository secrets (not in the environment `release`), so that the next-snapshot pull request starts its checks on its own. Done as the App `off-release-bot` with organisation secrets (2026-12-09); `release.yml` passes them to the publish stage by name

## 12. Check by the factory

- **Date:** 2026-12-06 (PROJ-1, issue #5)
- **Result:** no contradiction with tier `compose` or with "this project deploys nothing", so no question to the human. `.factory/delivery.json` is valid against the schema of factory-pipelines v0.3.2 and matches this document; it is unchanged. Documentation gaps closed in this document (listed below). No secret value found in the repository (gitleaks over the whole history, no findings).
- **Basis:** `docs/briefing.md`, `docs/PRD.md`, `docs/stack.md`, the specs of PROJ-2 and PROJ-3, `.factory/delivery.json`, `.factory/setup.json`, `.github/`, the skeleton and the Software Factory operations conventions with their `operations.en.md` template. There is no app code yet beyond the skeleton (`CatalogueInfo`), so the check is against briefing, PRD and stack.
- **Briefing superseded by the PRD:** the briefing still names publisher accounts with API tokens and personal data (name, e-mail address) in the OFC; the PRD moved accounts to the gateway, so the only personal data here is the gateway `sub`. This document follows the PRD.

| Checked item | Result |
|---|---|
| State | PostgreSQL `db`, S3 bucket `ofc-artifacts`, optional blob directory `ofc-blobs`, memory caches: listed with their backup decision (section 3). Added: temporary upload files (no backup, writable temporary directory needed), the Flyway schema history in `db`. `state: []` stays, reason under "Deviations" |
| Dependencies | PostgreSQL → `db`, S3-compatible store (or blob directory) → `storage`, gateway JWKS → `gateway-jwks`: equal to `health.components`. Issuer JWKS endpoints, GHCR, secret store and (added) Maven Central documented as not checked, with reasons (section 4) |
| Requirements | data protection, retention, network controls of Section 13, untrusted input, byte fidelity, no trust authority, authentication, id ownership, data location, availability, scale and memory: mapped (section 8). Added: legal deletion including backups, personal data in logs, the gateway JWKS on a private network, and erasure requests for provenance as an open product decision for PROJ-5 or PROJ-12 |
| Tier | `compose` for the CI test environment only; nothing contradicts it. Data location (EU), PITR, object lock and rate limiting are requirements for the combined deployment, not for this project |
| Secrets | `HEALTH_TOKEN_FILE`, `OFC_DATABASE_PASSWORD_FILE`, `OFC_S3_SECRET_ACCESS_KEY_FILE`; added: the refused `HEALTH_TOKEN` variable and the deletion credential of PROJ-12, which uses the same names with a stronger credential (section 6). No secret values in the repository |
| Environments | only `test`, matching `.factory/delivery.json`. `environments.test.e2e: true` and `services: deploy/compose.test.yml` take effect with PROJ-2, which adds the compose file, the `Dockerfile` and the `e2e` command and enables the `pull_request` and `push` triggers; until then the caller workflow starts only manually |
| Template sections | sections 1 to 11 filled in or marked "not applicable" with a reason; no placeholders or fill-in hints left |
