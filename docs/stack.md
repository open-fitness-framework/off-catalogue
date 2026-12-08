# Stack

> Decided with `/init` on 2026-12-06. The Software Factory reads this file before every architecture, build and QA phase and follows it.

- **Language / runtime:** Java, minimum version 21 (`maven.compiler.release=21`); CI tests on Java 21 and 25 (`java_versions` of the delivery pipeline).
- **Framework:** multi-module Maven build (parent `off-catalogue-parent`); HTTP adapter on **Javalin 7** (Jetty 12, virtual threads) with Jackson 3 as its JSON mapper; commands (`ofc serve`, `ofc migrate`, operator commands) on **picocli**.
- **UI:** read-only HTML pages rendered on the server with **jte** (templates precompiled at build time), styled after open-fitness-framework.org (see `docs/design-system.md`); no client-side JavaScript. The HTTP API is described by a hand-written **OpenAPI 3.1** document (`off-catalogue-server/src/main/resources/openapi/openapi.yaml`), served at `/openapi.json`; no generated code, no annotations: the implementation is tested against the document.
- **Data storage:**
  - **PostgreSQL** for metadata, id ownership, the search indexes and the bytes of reports, profiles and assertion definitions (`bytea`, at most 1 MiB each); "definitions used, with their parameters" in a normalised statement table plus `jsonb` where a GIN index is needed;
  - **S3-compatible object store** for evidence and every other artifact type (methods, schemas, schema bundles, codelists, configurations), behind the `BlobStore` interface: `S3BlobStore` for production, `FileBlobStore` (content-addressed directory) for development and tests. Keys `sha256/<hex>`, write-once (conditional put `If-None-Match: *` on S3, atomic rename on the filesystem).
- **Migration tool:** Flyway, SQL migrations only, run by `ofc migrate` (never at `serve` start).
- **Login:** none in the OFC. Writes need a JWT signed by the gateway of the combined deployment; the OFC verifies it (issuer, audience, JWKS URL; ES256 and RS256; `exp`/`nbf` with 60 s tolerance) and checks one configurable role claim. Without a configured gateway the write endpoints are off; reads stay public. `/health` uses a token read from `HEALTH_TOKEN_FILE` (never an environment variable).
- **Libraries (runtime):**
  - `org.open-fitness-framework:off-core` (released versions from Maven Central only; 0.1.0 at `/init`): strict JSON, the model and validation of reports, profiles and definitions, JCS, digests, `ArtifactRef`, JWS parsing and signature verification;
  - Jackson 3 (`tools.jackson`), the generation off-core uses; no Jackson 2 on the classpath;
  - Javalin 7 (brings Jetty 12), jte (templates precompiled by `jte-maven-plugin`, rendered directly with `gg.jte.TemplateEngine`; Javalin's rendering plugin is not needed), picocli;
  - PostgreSQL JDBC driver, HikariCP, JDBI 3 (core and SQL object API), Flyway (loaded only by `ofc migrate`);
  - AWS SDK for Java v2, `s3` with the `url-connection-client` HTTP client (no Netty, no Apache client), path-style access configurable, checksum calculation `WHEN_REQUIRED` for compatibility with S3-compatible stores; the client is created on first use;
  - the JDK's networking (`java.net` sockets and `javax.net.ssl`) for issuer and gateway JWKS, in the fetcher of PROJ-5 (`…catalogue.fetch`), with the network controls of Section 13 (HTTPS only, except plain HTTP for the gateway JWKS from a host on the allowlist (PROJ-5); resolved addresses checked and private, loopback and link-local addresses blocked unless allowlisted; the connection goes to the checked address; redirect, size and time limits). Not the JDK `HttpClient`: it cannot be pinned to the checked address (PROJ-5 design);
  - SLF4J 2.0 with Logback; one JSON object per line through the OFC's own encoder (`…server.logging.JsonLineEncoder`, PROJ-13: Logback's `JsonEncoder` cannot write `ts`, `event` and top-level typed fields); events are logged with SLF4J's fluent API, the event name as message and the fields as key-value pairs;
  - **Prometheus Java client 1.x** for metrics (PROJ-13): `prometheus-metrics-core`, `prometheus-metrics-exposition-textformats` (text format only, no protobuf) and `prometheus-metrics-instrumentation-jvm`; small idle footprint, no further dependencies. The management port runs on the JDK's built-in HTTP server (`com.sun.net.httpserver`), only when `OFC_METRICS_ENABLED=true`;
  - JSpecify (`@Nullable`).
- **JWT / JWS:** the JDK's crypto plus strict parsers, as in off-core and off-engine; report signatures through off-core. No JOSE library at runtime; Nimbus JOSE+JWT in test scope only.
- **Tests:**
  - JUnit 5 + AssertJ for unit tests in every module;
  - PostgreSQL integration tests on **embedded PostgreSQL** (`io.zonky.test:embedded-postgres`), because the factory's job container has no Docker daemon; no Testcontainers;
  - `BlobStore` contract tests: against `FileBlobStore` everywhere, against MinIO in the CI test environment;
  - `off-catalogue-e2e`: end-to-end tests against `BASE_URL` (the built image with PostgreSQL and MinIO from `deploy/compose.test.yml`); every response is validated against `openapi.yaml`; test keys (issuers, gateway) are generated at test time, never committed;
  - performance run (PROJ-10, `off-catalogue-e2e`, `PerformanceRunIT`, Maven profile `performance`): **not** part of every build and never run on pull requests. It runs when started by hand on any branch (workflow `performance`, or locally with Docker: `./mvnw -B -Pperformance -pl off-catalogue-e2e -am -DskipTests verify`) and in every release, release rehearsal and manually started release dry run, with the image to be published, before the approval (`release.yml`); a failure there publishes nothing. It seeds 1 million reports generated from a fixed seed with `COPY` (the seeded rows are checked against the rows the API stores, AC-5), fails on any sequential scan on a catalogue table in the plans PostgreSQL logs during the measurements (hard gate), measures the four p95 budgets of the PRD (above twice the budget fails; only on a GitHub-hosted runner), and checks 16 concurrent clients against the 512 MB limit and the idle RSS ≤ 256 MB after start and after load. The per-feature `EXPLAIN` tests on 100,000 rows in embedded PostgreSQL stay the guard in every build. Details: `docs/operations.md`, runbook "Performance run".
- **Quality:**
  - Spotless with google-java-format (pinned as in off-core);
  - Error Prone + NullAway (JSpecify mode);
  - `-Xlint:all -Werror`;
  - JaCoCo gates per module (≥ 90 % line and ≥ 85 % branch for `off-catalogue-core`; `off-catalogue-server` gates set by the features that add code);
  - ArchUnit: `off-catalogue-core` depends on no HTTP, jte or picocli class; `java.net` only in the JWKS fetcher and the S3 blob store packages;
  - actionlint for workflows; hadolint for the `Dockerfile` (from PROJ-2);
  - reproducible JARs (`project.build.outputTimestamp`).
- **Package manager / build:** Maven via the Maven Wrapper (`./mvnw`), versions of all libraries and plugins as properties in the parent POM. `.java-version` (`21`) tells the factory-pipelines checks and E2E steps which JDK to set up; keep it equal to `maven.compiler.release` (the enforcer fails the build if they differ).
- **Image:** `Dockerfile` in the repo root: Eclipse Temurin 21 JRE, non-root user, build arguments `GIT_COMMIT` and `APP_VERSION`, JVM sized by `-XX:MaxRAMPercentage=60`, G1 with `-XX:G1PeriodicGCInterval=30000`, `-XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30` and `MALLOC_ARENA_MAX=2` so the idle RSS returns below 256 MB after load (PROJ-10). Default command `ofc serve`; `ofc migrate` runs from the same image. Published as `ghcr.io/open-fitness-framework/off-catalogue` (amd64).
- **Dependency updates:** Dependabot (Maven, GitHub Actions, Docker).
- **Hosting:** none in this project (see `docs/operations.md`). Delivered as the OCI image on GHCR; it runs in the combined OFE + OFC + OVA deployment.
- **License:** Apache License 2.0. The web fonts (Bricolage Grotesque, Schibsted Grotesk) are under the SIL Open Font License 1.1, shipped with their license.
- **Stack packs:** `postgres`, with these deviations (see `docs/operations.md`): secrets as mounted files and `OFC_DATABASE_URL` instead of `DATABASE_URL`; the migrate command is `ofc migrate`; factory tests use embedded PostgreSQL instead of PGlite. No Java pack exists in the factory; the key conventions are below.

## Conventions

**Coordinates and packages**
- groupId `org.open-fitness-framework`; artifactIds `off-catalogue-parent`, `off-catalogue-core`, `off-catalogue-server`, `off-catalogue-e2e`. Nothing is published to Maven Central. Version `0.1.0-SNAPSHOT` until the first release.
- Base package `org.openfitnessframework.off.catalogue`:
  - `…catalogue` (`off-catalogue-core`): the façade `Catalogue` with subpackages `store` (artifacts, `BlobStore`, pinned retrieval), `ownership`, `publication` (profiles, definitions, other artifacts), `ingest` (reports, JWKS fetching and cache, evidence checks, equivocation), `index`, `search`, `issuer`, `db` (JDBI repositories);
  - `…catalogue.server` (`off-catalogue-server`): routes, gateway JWT, problem details, OpenAPI serving, `pages` (jte), `dcat`, `cli` (picocli commands).
- No JPMS modules: nothing is published as a library. Layering is enforced with ArchUnit.

**Layout**
```
pom.xml                                         parent: versions, plugins, quality gates
off-catalogue-core/                             domain, storage and database access; no HTTP
  src/main/resources/db/migration/              Flyway migrations (V<n>__<name>.sql)
off-catalogue-server/                           Javalin adapter, openapi.yaml, pages, DCAT, `ofc` commands; builds the runnable JAR
  src/main/jte/                                 page templates
  src/main/resources/static/                    CSS, fonts (with OFL license), favicon
off-catalogue-examples/                         the example environment's helper of PROJ-11 (not published)
off-catalogue-preview/                          the factory preview: embedded PostgreSQL + the examples + `ofc serve` (PROJ-15, not published)
off-catalogue-e2e/                              end-to-end tests against BASE_URL and the performance run (not published)
scripts/pages/                                  accessibility (axe-core) and HTML (Nu checker) check of the pages, run by the `e2e` command (PROJ-15)
deploy/compose.test.yml                         OFC + PostgreSQL + MinIO for CI (PROJ-2)
deploy/compose.perf.yml                         overlay for the performance run: PostgreSQL settings, plan logging (PROJ-10)
Dockerfile                                      image (PROJ-2)
```

**Rules**
- The core knows no HTTP, jte or picocli. Adapters only translate between their protocol and the core API.
- Bytes are stored and served exactly as received. Parsed models are used for validation and indexing only; responses stream the stored bytes. The digest is computed over the received bytes while they stream.
- No API field, header, log event or page says or implies validity, trust or fitness ("verified", "valid", "trusted", "fit").
- Every list query has a limit and keyset pagination; no `OFFSET`, no exact total counts. Every new query on the report tables comes with an index and an `EXPLAIN` test.
- The ownership check and the write of a new id or version happen in one transaction, backed by a unique constraint.
- Migrations follow the `postgres` stack pack: never changed after merge, expand/contract for breaking changes.
- No tokens, request bodies, key material or URL query strings in logs, errors or exception messages.
- Clock and id generator are injected, so that tests are deterministic.
- Spec ambiguities become issues on the specification repository, not silent decisions in code.

## Commands

Defined in `.factory/setup.json`: `install`, `checks` (including the platform checks `delivery-config` and `workflows`; PROJ-2 adds `dockerfile` and `compose-test`) and `e2e` (from PROJ-2). `preview` (PROJ-15) runs `scripts/preview.sh`: the module `off-catalogue-preview` (`target/ofc-preview.jar`, built by `install`) starts embedded PostgreSQL in a temporary folder, runs the migrations, stores the core specification examples vendored by PROJ-11 directly through the core (definitions and profiles through the publication checks, the reports signed at start as in PROJ-11 and ingested with an issuer key lookup that answers from the examples' public keys, each example's trust policy as a `configuration` artifact) and then runs `ofc serve` on `$PORT` on all interfaces with the filesystem store and without a gateway. As root it starts as the user `nobody`, because PostgreSQL refuses to run as root. The preview module is never part of the image and is not published.
