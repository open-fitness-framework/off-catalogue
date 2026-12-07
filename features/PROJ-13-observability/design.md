# Design: PROJ-13 Application Observability

**Spec:** [spec.md](spec.md)

## A) Components
```
ofc (every command)
+-- Log setup (chosen before the first log line)
|   +-- target: stdout for `ofc serve`, stderr for every other command
|   +-- level: OFC_LOG_LEVEL for the OFC's own events (default INFO), libraries never below WARN
|   +-- JSON line encoder: ts, level, event, requestId, publisher, typed event fields,
|       error / stackTrace, library lines as `library.log`
|
ofc serve
+-- API port (PORT)
|   +-- Request id step (first): takes over a valid X-Request-Id or generates one,
|   |   returns it, attaches it to every log line of the request
|   +-- Gateway authentication: attaches the gateway `sub` as `publisher` to the request's lines
|   +-- Routes of PROJ-3 … PROJ-16 (unchanged behaviour; their events become typed JSON events)
|   +-- Request end: `http.request` line (DEBUG for reads, INFO for writes) and the request metrics
|   +-- /metrics on this port: 404 (no such route)
+-- Management port (OFC_METRICS_PORT, only with OFC_METRICS_ENABLED=true)
|   +-- GET /metrics: Prometheus text format
+-- Metrics registry
    +-- request, ingest, publication, upload, JWKS, store, blob store, pool, query metrics
    +-- JVM and process metrics, ofc_build_info
```

## B) Data Model
Nothing is stored. Two kinds of output:

**A log line** is one JSON object per line:
- `ts` (UTC, milliseconds, e.g. `2026-12-07T08:30:54.123Z`), `level`, `event` (stable dotted name);
- `requestId` while a request is handled, `publisher` (gateway `sub`) once a write is authenticated;
- the event's own fields as top-level members with their JSON types (numbers as numbers, booleans as booleans);
- `error` (exception class) on error events, `stackTrace` only for an unexpected error (`500 INTERNAL_ERROR`);
- for libraries only: `event` `library.log`, `logger`, `message`.

**A metric** is a counter, gauge or histogram in the process memory; label values come only from fixed sets in the code (route templates, methods, statuses, problem codes, artifact types, results, query names) or the build. A route that matches nothing is labelled `unmatched`, an unknown method `OTHER`.

The **event catalogue** lives in `docs/operations.md` (section 5): every event with level and fields.

## C) Technical Decisions
- **Own JSON encoder for Logback instead of Logback's `JsonEncoder`:** Logback's built-in encoder has fixed field names (`timestamp` in epoch millis, `loggerName`, nested key-value lists) and cannot produce `ts`, `event` and top-level typed fields. A small encoder in the server module writes exactly the agreed shape and escapes every string itself, so quotes, backslashes and non-ASCII in a `sub` always give valid JSON (EC-5).
- **Events as SLF4J key-value pairs:** every OFC log call names its event as the message and adds fields as key-value pairs, so numbers stay numbers and no field is ever text inside a message. The existing event names stay; their `key=value` text becomes members.
- **One configuration file, the target chosen at start:** `ofc` decides before the first log line whether the command is `serve` (stdout) or another command (stderr), so that command results on stdout are never mixed with log lines (AC-2).
- **Request id and publisher in the logging context of the request thread:** every line written while the request is handled, including those of the core (ingest, store, JWKS), carries them without passing them through every method. The context is cleared at the end of every request.
- **Access line and request metrics at the end of the request:** Javalin's request logger runs after the response is complete and knows the status and duration; the route template comes from the matched endpoint, never the concrete path or query string. The problem code is noted when a problem answer is written. A client that disconnects during a download still gets one `http.request` line with the status sent (EC-4).
- **Logging never fails a request:** the console appender drops lines it cannot write instead of throwing; a broken or closed stdout cannot fail a request (EC-2).
- **Unexpected errors get the full stack trace, expected refusals only their code**, as decided in the spec.
- **Metrics library: the Prometheus Java client (1.x)**, core, text format and JVM instrumentation only. It has no further dependencies, a small idle footprint and produces the standard JVM and process metrics (including resident memory). Recorded in `docs/stack.md`.
- **Management port on the JDK's built-in HTTP server:** a second Javalin/Jetty server would cost more memory for one endpoint; the JDK server is already in the runtime. It is only created when `OFC_METRICS_ENABLED=true`; otherwise no port is touched (AC-11, AC-15). A port in use, or equal to `PORT`, stops the start with exit code `2` and names the port (AC-15, EC-6).
- **Metric definitions in the core, exposition in the server:** the core counts what it knows (stored artifacts, ingest equivocations, JWKS fetches and cache, query durations, blob store operations); the server counts requests, ingests, publications and uploads, and serves the registry. The core stays free of HTTP.
- **Query durations by name:** every database access goes through one shared JDBI setup that times statements; the query name is the repository method (e.g. `ArtifactQueries.findByDigest`), a fixed set from the code, `other` for anything else.
- **Event catalogue guarded by a test:** a test reads all event names from the code and fails when one is missing from the catalogue in `docs/operations.md` (AC-9). A second test runs real requests, uploads, publications, ingests and an unexpected error with known secrets and checks that no line contains them (AC-10).
- **Commands use the same log setup:** `OFC_LOG_LEVEL` applies to every `ofc` command; an invalid value makes `ofc serve` (and the other commands) exit with `2`.

## D) Dependencies
- `io.prometheus:prometheus-metrics-core`: counters, gauges, histograms
- `io.prometheus:prometheus-metrics-exposition-textformats`: the Prometheus text format (without the protobuf format)
- `io.prometheus:prometheus-metrics-instrumentation-jvm`: standard JVM and process metrics

## E) Backend Needed?
Yes: it is a change to the server itself (logging, request handling, a management port). No new storage.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none (logs go to stdout/stderr, metrics live in memory).
- **New secrets (names only):** none.
- **New configuration:** `OFC_LOG_LEVEL`, `OFC_METRICS_ENABLED`, `OFC_METRICS_PORT`, documented in `docs/operations.md` with the event catalogue, the metrics and their labels, and the requirement that the management port is never routed through the gateway. `observability.metrics` in `.factory/delivery.json` stays `false`.
- **Test environment:** `deploy/compose.test.yml` runs the OFC with metrics on and publishes the management port; the E2E tests check the log format of the container and `ofc_build_info`.
- **Feature flag:** none (metrics are configuration, off by default).

## Decision Log
- **Decision:** own Logback encoder | **Alternative:** Logback `JsonEncoder` or logstash-logback-encoder | **Trade-off:** a little more own code; the built-in one cannot produce the agreed field names, and logstash-logback-encoder would add Jackson 2, which the stack forbids (2026-12-07)
- **Decision:** Prometheus Java client | **Alternative:** Micrometer with its Prometheus registry | **Trade-off:** no vendor-neutral facade; in exchange fewer jars, smaller footprint and exactly the Prometheus names the spec lists (2026-12-07)
- **Decision:** JDK HTTP server for the management port | **Alternative:** a second Javalin instance, or the Prometheus HTTP exporter | **Trade-off:** a few lines of own code; no second Jetty and no protobuf dependency (2026-12-07)
- **Decision:** one process-wide metrics registry | **Alternative:** a metrics object passed into every core class | **Trade-off:** global state; but every constructor of the core stays as it is, and tests compare counter differences, so other tests in the same JVM do not disturb them (2026-12-07)
- **Decision:** `http.request` level by read vs. write | **Alternative:** by HTTP method (AC-8 before the answer on #43) | **Trade-off:** `POST /v1/reports/search` is a read and logs at `DEBUG`; its volume stays visible in `ofc_http_requests_total` (2026-12-07)

## Implementation
- **Logging:** `JsonLineEncoder` (server, `logging`) writes the lines; `LogSettings` reads `OFC_LOG_LEVEL` and chooses stdout/stderr in `Ofc.main` before the first line; `RequestContext` holds `requestId` and `publisher` in the logging context of the request thread. `ofc serve` writes through Logback's `AsyncAppender` with `neverBlock` (lines are dropped instead of blocking a request); the commands write directly to stderr, so no line is lost at exit. Logback's own status output is switched off, so that it never mixes with command results.
- **Events:** every log call uses SLF4J's fluent API (`setMessage("<event>")` plus `addKeyValue`). The core no longer adds `publisher` to its events itself: the request context adds it once to every line of a write. Two field names changed so that `error` always means an exception class: `health.component_down` now has `cause` (was `error`), and `ownership.reassigned` names the new owner `newPublisher` (was `publisher`, which now always means the caller).
- **Access log:** `RequestLog` (a Javalin `before` handler and the request logger) takes over or generates the request id, and at the end logs `http.request` and counts the request. The problem code is noted by `Problems.write`.
- **Metrics:** `CatalogueMetrics` (core) holds the registry and the core metrics; `ServerMetrics`, `ProcessMetrics` and `MetricsServer` (server, `metrics`) the rest. Query durations come from a JDBI `SqlLogger` installed by `Jdbis.create` on every JDBI instance; names come from the SQL constants of the `*Queries` classes or a `ofcQuery` attribute for queries built at run time (`ReportSearch.search`, `IssuerDirectory.list`). Blob store operations are counted by the `MeteredBlobStore` wrapper.
- **Deviation from the plan:** none in substance. Command errors (`ofc: <Exception>: …` on stderr, exit `2` or `3`) stay the plain text diagnostics they were; they are the command's own answer, not log lines.
