# Operations: off-catalogue

> Created by `/init` on 2026-12-06. Basis: the Software Factory operations conventions (`conventions/README.md` in the factory repo).
> **This project does not deploy the OFC.** It delivers an OCI image. The OFC runs as part of a combined OFE + OFC + OVA deployment (its own project, not yet set up), which owns environments, hosts, secrets, backups, the authentication gateway and monitoring. This project builds everything the *application* has to provide for that: the image, migrations, health endpoints, structured logs and metrics. Every deviation is listed under "Deviations" with a reason.
> **Never put secret values here**, only their names.

## 1. Environments and placement

| Environment | Host | Domain | Port (127.0.0.1) | Trigger | Data |
|---|---|---|---|---|---|
| test | GitHub runner (CI only) | – | – | every PR (from PROJ-2) | synthetic test data and test keys generated at test time (`deploy/compose.test.yml`, test fixtures) |
| staging | – (combined deployment project) | – | – | – | – |
| production | – (combined deployment project) | – | – | – | – |

The test environment runs the OFC image (`ofc migrate`, then `ofc serve`, reachable at `http://localhost:8080`, container memory limit 512 MB) with PostgreSQL and MinIO. Credentials there are recognisable test values, not secrets. PostgreSQL (`5432`) and MinIO (`9000`) are published on the runner, so that the E2E tests seed the artifact store directly (PROJ-4); the memory and MinIO-down tests control the containers with the runner's `docker` command. The OFC there has a test gateway configured (PROJ-5): the E2E tests generate ES256 and RS256 keys at test time and serve their JWKS from the runner on port `8099`; the container reaches it as `host.docker.internal` (on `OFC_FETCH_ALLOWED_HOSTS`). For report ingest (PROJ-7), the one-off step `test-tls` runs `deploy/test-tls.sh` with the image's `keytool` before the OFC starts: it generates a throwaway test CA and a TLS key and certificate for `host.docker.internal` into `OFC_TEST_TLS_DIR` (default `/tmp/ofc-test-tls` on the runner, outside the repository; the CA's own key is deleted after signing). The OFC trusts that CA through `OFC_FETCH_CA_FILE`; the E2E tests serve the issuer JWKS over HTTPS from the runner on port `8443` with that key and sign reports with ES256 keys they generate themselves. Nothing of it is committed.

`ci.yml` and `delivery.yml` skip changes that touch only `docs/**`, `features/**` or `*.md` files in the repository root (`paths-ignore`, set up by PROJ-2, as in off-engine). The required checks (commit messages, secret scan) always run.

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

- **Logs and host metrics:** not shipped from this project (no host). The application writes JSON lines to stdout (`ts`, `level`, `event`, `requestId`, `publisher` = gateway `sub` on writes), never tokens, request bodies, key material or URL query strings, so that Grafana Alloy in the combined deployment can collect them without changes (PROJ-13).
- **App metrics (`/metrics`):** available behind a configuration switch (Prometheus format: requests, ingest results by problem code, JWKS fetches and cache hits, query durations, pool usage), off by default, served on a management port the gateway does not route (PROJ-13). `observability.metrics` in `.factory/delivery.json` stays `false` because nothing is deployed here.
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

**Open for PROJ-12:** legal deletion on S3 removes every object version, which needs a credential allowed to bypass governance-mode retention (runbook "Legal deletion"). Whether the deletion command uses a separate credential for this (recommended, so that `ofc serve` never holds that right) and under which `…_FILE` name is decided in the spec of PROJ-12; the name is added to the table above then.

Configuration, not secret (names proposed here, final names and the limits are set by the specs):
- HTTP and JVM (final since PROJ-2): `PORT` (default `8080`, all interfaces), `JAVA_OPTS` (default `-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError`);
- database (final since PROJ-2): `OFC_DATABASE_URL` (JDBC URL without credentials, e.g. `jdbc:postgresql://db:5432/ofc`), `OFC_DATABASE_USER`, and the secret file `OFC_DATABASE_PASSWORD_FILE` (one trailing line break is ignored);
- blob store (final since PROJ-4): `OFC_BLOB_STORE` (`s3` or `file`, required by `ofc serve`), `OFC_S3_ENDPOINT` (empty for AWS), `OFC_S3_REGION` (default `us-east-1`), `OFC_S3_BUCKET`, `OFC_S3_ACCESS_KEY_ID`, `OFC_S3_PATH_STYLE` (default `false`), the secret file `OFC_S3_SECRET_ACCESS_KEY_FILE` (read at start, one trailing line break ignored), `OFC_BLOB_DIR` (file store only); the S3 client is created on first use with 2 s to connect and 10 s per read;
- gateway (final since PROJ-5): `OFC_GATEWAY_ISSUER`, `OFC_GATEWAY_AUDIENCE`, `OFC_GATEWAY_JWKS_URL` (all three or none; without them every authenticated endpoint answers `503` and reads work; `https`, or `http` only for a host on `OFC_FETCH_ALLOWED_HOSTS`), `OFC_GATEWAY_ROLE_CLAIM` (default `roles`), `OFC_GATEWAY_ROLE_VALUE` (default `ofc:publish`), `OFC_GATEWAY_PUBLISHER_LABEL_CLAIM` (optional; no labels without it), `OFC_GATEWAY_JWKS_MAX_AGE` (default `1h`; durations as `30s`, `5m`, `1h` or ISO-8601 `PT1H`). The gateway JWKS is fetched in the background at start, refetched every 5 minutes (after 30 seconds when a fetch failed) and once per unknown `kid`, at most every 30 seconds;
- `OFC_PUBLIC_BASE_URL` (final since PROJ-4): absolute http(s) URL for `Location`, `href` and `next`; root-relative links without it;
- JWKS fetching (Section 13, final since PROJ-5): `OFC_FETCH_ALLOWED_HOSTS` (comma-separated host names or IP literals, compared case-insensitively: they may resolve to private addresses and serve the gateway JWKS over plain `http`), `OFC_FETCH_MAX_BYTES` (default `65536`), `OFC_FETCH_TIMEOUT` (default `5s`, for the whole fetch including at most 3 redirects), `OFC_FETCH_CA_FILE` (final since PROJ-7, optional: a PEM file with CA certificates trusted for all JWKS fetches in addition to the JDK's trust store, e.g. a company CA of an internal issuer; public certificates only: a file that cannot be read, contains no certificate or contains private key material makes `ofc serve` exit with code `2`);
- issuer JWKS (report ingest, final since PROJ-7, fixed limits, not configurable): the issuer URI of a report is fetched over HTTPS only (plain HTTP never, also not for allowlisted hosts) as `application/jwk-set+json` or `application/json`; only the EC P-256 key with the exact `kid` is used. The parsed keys are cached per issuer for **10 minutes**, for at most **1,000 issuers** (the least recently used one is dropped); an unknown `kid` causes one refetch; an issuer is fetched **at most once every 30 seconds**, and within that time the last result applies. Memory: only public keys, a few KiB per issuer; issuer URIs longer than 2048 characters are neither fetched nor cached (`422`). A permanent failure (no usable JWKS) answers `422 ISSUER_JWKS_UNUSABLE`, a temporary one (time limit, connection, DNS or TLS failure, `5xx`, `429`) `503 ISSUER_JWKS_UNAVAILABLE` with `Retry-After`; both are logged as `jwks.fetch_failed` with the issuer's scheme, host and path;
- uploads (final since PROJ-16), all read at start; an invalid value makes `ofc serve` exit with code `2` and name the setting:
  - `OFC_UPLOAD_MAX_BYTES_<TYPE>`: size limit of one upload in bytes, a positive whole number; defaults `…_EVIDENCE` 16777216 (16 MiB), `…_SCHEMA_BUNDLE` 67108864 (64 MiB), `…_CODELIST` 16777216 (16 MiB), `…_METHOD` 4194304 (4 MiB), `…_SCHEMA` 4194304 (4 MiB), `…_CONFIGURATION` 1048576 (1 MiB);
  - `OFC_UPLOAD_MEDIA_TYPES_<TYPE>`: comma-separated `type/subtype` entries without parameters, never empty; a setting replaces the default list of its type (lists in `openapi.yaml`, `POST /v1/artifacts`). `text/html`, `application/xhtml+xml`, `image/svg+xml`, `text/javascript`, `application/javascript` and `application/ecmascript` are refused for every type and not allowed in a list;
  - `OFC_UPLOAD_CONCURRENCY`: uploads in progress at once, 1 to 1024, default `4`; a further upload is answered `503 TOO_MANY_UPLOADS` with `Retry-After`;
  - `<TYPE>` is `EVIDENCE`, `SCHEMA_BUNDLE`, `CODELIST`, `METHOD`, `SCHEMA` or `CONFIGURATION`;
  - worst-case temporary space: concurrency × the largest size limit, 256 MiB by default (section 3); an upload that sends no bytes for 30 seconds is aborted.

**Dependency on Infisical:** none in this project. The combined deployment decides how it provides the files and variables above.

**Release (PROJ-14):** the image is pushed to GHCR with the workflow's `GITHUB_TOKEN`, and the attestations use GitHub's OIDC token of the run; no release secrets. Test keys and test tokens are generated at test time and never committed: the secret scan in `factory-verify` and CI blocks private keys, JWS and tokens in the repository.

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
| No trust authority (Section 12) | no API field, header, log event or page says or implies validity, trust or fitness; search returns candidates, including negative reports |
| Authentication | no login in the OFC; gateway-signed JWT plus one role claim for writes; without a gateway the write endpoints are off; reads are public |
| Id ownership | the first publisher (`sub`) of an artifact id owns it, per exact id; report ids and evidence have no owner; an id keeps the artifact type of its first publication; reassignment is an operator command (runbook "Ownership reassignment") |
| Requirements on the gateway (PROJ-5) | the combined deployment's gateway must: (1) issue a `sub` that is unique and stable across identity providers (a changed `sub` is a new publisher that owns nothing; moves need `ofc ownership reassign --from`); (2) send the publisher label only in a claim that the publisher terms declare public, because the OFC shows it in public responses (`publisherLabel`); (3) sign with `ES256` (P-256) or `RS256` (at least 2048 bits) with a `kid`, and set `iss`, `aud`, `exp` and `sub`; (4) if its JWKS URL is on a private network (or plain `http`), have that host on `OFC_FETCH_ALLOWED_HOSTS` |
| Retention | indefinite; withdrawal hides from search; legal deletion by operator command with a tombstone |
| Legal deletion | operator command (PROJ-12, runbook below): bytes removed from PostgreSQL and every object version from the bucket, a tombstone kept (`410 Gone`), the deletion logged. Copies in backups disappear only when the backups expire: the combined deployment documents its backup retention so that a deletion is complete within it, and object lock stays in governance mode (section 3) |
| Data location | EU: a requirement for the combined deployment (PostgreSQL and bucket in the EU) |
| Availability target | none of our own; decided by the combined deployment |
| Scale and performance | designed for 1 million reports; p95 budgets: 50 ms snapshot-binding search, 200 ms requirements search, 20 ms pinned retrieval, 200 ms ingest with cached JWKS; no sequential scan on report tables (PROJ-10) |
| Memory | 512 MB container limit for E2E and performance tests; idle RSS ≤ 256 MB; lazy initialisation and bounded caches only |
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
| factory-pipelines version | `v0.3.2` instead of `v0.1.0` in the caller workflow and the `delivery-config` check | Java support (JDK from `.java-version`) exists only from v0.3.1; v0.3.2 fixes projects in the repository root. off-engine made the same change | 2026-12-06 |
| MinIO image in the test environment | `cgr.dev/chainguard/minio` (`latest-dev`, pinned by digest) instead of `minio/minio` | MinIO no longer publishes community images on Docker Hub or Quay; Chainguard builds MinIO from source. Dependabot does not read compose files, so the digest is bumped by hand (PROJ-2) | 2026-12-06 |

## 10. Runbooks

- **Release (PROJ-14):** one version pull request, one tag, one approval. The workflow `.github/workflows/release.yml` builds once, tests what it built and publishes exactly that, never without approval.
  - **What a release publishes:** the image `ghcr.io/open-fitness-framework/off-catalogue` (`linux/amd64`) with the tags `X.Y.Z` (never moved) and `X.Y` (the highest released patch of that line; a later patch of an older line, e.g. `0.1.4` after `0.2.0`, moves only `0.1`), never `latest`; the OCI labels `version`, `revision` (the tagged commit), `source`, `licenses`, `title`, `description`; build-provenance and SBOM attestations for the image and for the runnable JAR; the GitHub Release `vX.Y.Z` with the `CHANGELOG.md` section as notes plus the image reference with digest, `ofc-X.Y.Z.jar`, its SBOM `ofc-X.Y.Z.cdx.json`, the image SBOM `off-catalogue-X.Y.Z-image.spdx.json` and `SHA256SUMS` over every attached file.
  - **1. Prepare (pull request):** on a branch, move the entries of `## [Unreleased]` in `CHANGELOG.md` into a new section `## [X.Y.Z]`, then run `scripts/release/prepare X.Y.Z`. It fails without changing anything if the version is not `MAJOR.MINOR.PATCH` or the section is missing; otherwise it dates the section and sets `X.Y.Z` (and `project.build.outputTimestamp`) in every POM. Optionally run `scripts/release/dry-run X.Y.Z` locally (`--image` also builds and tests the image). Commit, open a pull request, merge it after its checks.
  - **2. Tag:** `git tag vX.Y.Z <merged commit on main> && git push origin vX.Y.Z`. Every tag starts the workflow; a tag of another form (`v1.2`, `v1.2.3-rc.1`, `1.2.3`) or on a commit not on `main` fails in the first job "Mode and tag", before anything is built. So does a version that is already released (its GitHub Release or its image tag exists).
  - **3. Checks (automatic):** every POM has version `X.Y.Z` and no POM mentions a `-SNAPSHOT` (including dependencies such as off-core), `CHANGELOG.md` has the section, `./mvnw -B verify` passes on Java 21 and 25, every JAR manifest and `ofc version` show `X.Y.Z`, and a second build of the JARs is byte-identical. The image is built once from the tagged commit (`GIT_COMMIT`, `APP_VERSION` from the tag) into a registry that exists only in the job; its labels, `ofc version` and `/health` (version and commit) are checked, `deploy/compose.test.yml` runs with exactly that image and the E2E tests run against it, then Trivy scans it. A failing test or a critical vulnerability with a fix stops the run; critical findings without a fix are listed in the release notes. Nothing is published when a check fails: fix it on `main`, prepare a new patch version and tag again (a tag is never moved).
  - **4. Approve:** the job "Environment \"release\" requires approval" stops the run if the environment `release` does not exist or has no required reviewer (GitHub would otherwise create it without protection). Then the job "Publish (after approval)" waits for the maintainer: Actions → the run → "Review deployments" → `release` → approve. Without approval nothing is pushed and no GitHub Release is created; if nobody approves within GitHub's waiting limit (30 days), the run ends and can be re-run ("Re-run all jobs").
  - **5. Publish (automatic after approval):** the tested OCI archive is pushed by digest (no rebuild) and the pushed digest is compared with the tested one, `X.Y` follows if it is the highest patch, the attestations are created, then the GitHub Release.
  - **6. Next snapshot:** the job "Pull request to the next -SNAPSHOT" opens `release/next-snapshot-X.Y.Z` (all POMs to `X.Y.(Z+1)-SNAPSHOT`, an empty `## [Unreleased]`). A pull request opened with the workflow's token starts no workflows, so its required checks do not run on their own: **close and reopen the pull request** to start them, then merge it. Opening it needs "Allow GitHub Actions to create and approve pull requests" (Settings → Actions → General); without it the job pushes the branch and fails with a link to open the pull request by hand.
  - **Dry run:** Actions → release → "Run workflow" with `dry-run` on (default) and optionally a version. It runs steps 2 (without the tag checks) and 3, keeps `jar-X.Y.Z` (JAR and SBOM), `image-X.Y.Z` (the image as an OCI archive with its SBOM), `image-scan-X.Y.Z` and `release-X.Y.Z-dry-run` (`SHA256SUMS`) as workflow artifacts for 14 days and shows the release notes in the run summary; no approval, nothing pushed, attested or released. Without a version, a missing `CHANGELOG.md` section is only a warning. Pull requests that change the workflow, `scripts/release/`, the `Dockerfile`, `.dockerignore`, the image launcher or a `pom.xml` run the dry run automatically. `docker load` does not read the OCI archive; use `skopeo copy oci-archive:off-catalogue-oci.tar:off-catalogue docker-daemon:off-catalogue:X.Y.Z` to try it locally.
  - **Recovery when the GitHub Release fails after the push (EC-1):** the run fails in "Create the GitHub Release" (or in an attestation step) while the image is already on GHCR. Use **"Re-run failed jobs"** on the same run (within 7 days, while its workflow artifacts exist) and approve again: the job finds `X.Y.Z` already on GHCR with the tested digest, skips the push and creates the attestations and the release. Do not use "Re-run all jobs" or a new tag: that builds a new image whose digest differs, and the run stops because `X.Y.Z` is released. If `gh release create` left a draft release `vX.Y.Z`, delete the draft first (`gh release delete vX.Y.Z`, without `--cleanup-tag`); the tag `vX.Y.Z` stays. If the artifacts have expired, release the next patch version instead.
  - **Never:** move or delete a version tag (git tag `vX.Y.Z` or image tag `X.Y.Z`), or push images to GHCR by hand. A wrong release is fixed by the next patch release.
  - **First release only:** after it, make the package `off-catalogue` public (organisation → Packages → off-catalogue → Package settings → Change visibility), because the organisation's default is private and the combined deployment pulls without credentials.
- **Migrations:** run `ofc migrate` from the new image before switching `ofc serve` to it. Migrations follow expand/contract, so the previous image keeps working against the migrated database. Since PROJ-8, `ofc migrate` also writes the search index for reports and profiles stored before it (in pages of 500, idempotent, logged as `index.backfilled reports=<n> profiles=<n>`); on a large catalogue the first run after the upgrade takes correspondingly longer. If a stored document can no longer be read, the run stops with an error naming its digest.
- **Legal deletion (PROJ-12):** the operator runs the `ofc` deletion command with the digest and a reason category. It removes the bytes (for S3, every object version, with a credential that may bypass governance-mode retention) and the index rows, writes a tombstone and logs the deletion. Copies in backups are the deployment's responsibility.
- **Ownership reassignment (PROJ-5):** for ownership disputes, identity-provider moves and ids stored before PROJ-5 (which have no owner). Run from the image with the database settings only, like `ofc migrate`:
  - one id: `ofc ownership reassign --id <id> --to <new-sub>`;
  - every id of a publisher (e.g. after an identity-provider move): `ofc ownership reassign --from <old-sub> --to <new-sub>`.
  The command prints `Ids changed: <n>`, logs `ownership.reassigned` and exits `0`; afterwards only the new owner may add digests under those ids. It changes nothing and exits `2` (reason on stderr) for neither or both of `--id`/`--from`, an empty `--to` or one starting with `erased:`, an id the OFC does not hold, or a report id. Reassigning to the current owner changes nothing and says so. One transaction: everything or nothing.
- **Erasure of publisher provenance (PROJ-5):** on a GDPR erasure request for a publisher's `sub`: `ofc publisher pseudonymise --sub <sub>`. Every recorded occurrence of the `sub` (owner of ids, provenance of digests and of id + digest pairs) is replaced by one new pseudonym `erased:<uuid>`, and every label recorded by it is removed. The command prints the pseudonym and the number of records changed, logs `publisher.pseudonymised` with the pseudonym and the counts (never the erased `sub`), and exits `0`; for a `sub` that occurs nowhere it changes nothing and says so. The artifacts stay. The ids stay with the pseudonym: no token can carry an `erased:` sub, so nobody can add versions until an operator reassigns them. If the same `sub` comes back, it is a publisher that owns nothing. Keep the request and the printed pseudonym in the deployment's own records; log lines already collected are covered by the log retention.
- **Deploy, rollback, restore, recovery on a new host, incident:** in the combined deployment project.

## 11. One-time steps (human)

- [ ] GitHub Actions allowed, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [ ] GitHub Packages (GHCR) not blocked for the repository or organization
- [ ] Dependabot alerts and security updates on (Settings → Code security)
- [ ] Private vulnerability reporting on (Settings → Code security)
- [ ] Before the first release (PROJ-14): environment `release` with the maintainer as required reviewer, deployment branches and tags limited to tags `v*` (Settings → Environments); "Allow GitHub Actions to create and approve pull requests" on (Settings → Actions → General) for the next-snapshot pull request
- [ ] After the first release (PROJ-14): package `off-catalogue` public (organisation → Packages → Package settings)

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
| Secrets | `HEALTH_TOKEN_FILE`, `OFC_DATABASE_PASSWORD_FILE`, `OFC_S3_SECRET_ACCESS_KEY_FILE`; added: the refused `HEALTH_TOKEN` variable and the open deletion credential of PROJ-12 (section 6). No secret values in the repository |
| Environments | only `test`, matching `.factory/delivery.json`. `environments.test.e2e: true` and `services: deploy/compose.test.yml` take effect with PROJ-2, which adds the compose file, the `Dockerfile` and the `e2e` command and enables the `pull_request` and `push` triggers; until then the caller workflow starts only manually |
| Template sections | sections 1 to 11 filled in or marked "not applicable" with a reason; no placeholders or fill-in hints left |
