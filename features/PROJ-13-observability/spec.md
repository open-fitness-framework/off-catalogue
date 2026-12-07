# PROJ-13: Application Observability

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-4 (artifact store, byte and metadata endpoints)
- PROJ-5 (gateway authentication, JWKS fetcher and cache, operator commands)
- PROJ-6 (profile and definition publication)
- PROJ-7 (report ingest, issuer JWKS cache)
- PROJ-16 (upload of evidence and other artifacts)

## User Stories
- As an operator of the combined deployment I want structured JSON log lines with stable event names and a request id so that Grafana Alloy and Loki can collect and filter them without parsing text.
- As an operator I want to follow one request through the gateway's and the OFC's logs so that I can explain a refused publication or a slow download.
- As an operator I want metrics on requests, ingest, publication, uploads, JWKS fetches, storage and memory so that I can alert on failures and see whether the OFC meets its budgets.
- As a publisher's data protection officer I want the logs to contain no tokens, keys, request bodies or query strings so that collecting them creates no new risk.

## Out of Scope
- Shipping logs and metrics, dashboards and alerts (combined deployment)
- Tracing (e.g. OpenTelemetry spans)
- Log files, rotation or sampling (stdout and stderr only)
- Metrics labelled by issuer, host, publisher or any id
- Authentication on the management port (the deployment keeps it internal)

## Acceptance Criteria

**Log lines**
- [ ] AC-1: Given `ofc serve`, then every line on stdout is one JSON object with `ts` (RFC 3339, UTC, milliseconds), `level` and `event` (a stable dotted name, e.g. `artifact.stored`); the event's own fields are top-level members with their JSON types (numbers as numbers), never text inside a message.
- [ ] AC-2: Given the `ofc` commands (`migrate`, `ownership reassign`, `publisher pseudonymise`, `version`), then their log lines are the same JSON objects on stderr, and stdout carries only their results.
- [ ] AC-3: Given a line written while a request is handled, then it has `requestId`; given a write (an upload, publication or ingest), then its events also have `publisher` with the gateway `sub`.
- [ ] AC-4: Given an error event, then it has `error` with the exception class; given an unexpected error (an answer `500 INTERNAL_ERROR`), then it also has `stackTrace` with the full trace. Expected refusals (`4xx`, `503`) log their problem code and no trace.
- [ ] AC-5: Given a log line of a library (e.g. Jetty, HikariCP, the AWS SDK), then it is written only at `WARN` or above, as a JSON object with `event` `library.log`, `logger` and `message`.
- [ ] AC-6: Given `OFC_LOG_LEVEL` (`ERROR`, `WARN`, `INFO` or `DEBUG`, default `INFO`), then no line below that level is written; any other value makes `ofc serve` exit with code `2`.

**Request ids and access log**
- [ ] AC-7: Given a request with an `X-Request-Id` of 1 to 128 characters from `[A-Za-z0-9._-]`, then that value is the request id; otherwise the OFC generates one. Every log line of the request carries it as `requestId`, and the response has it in `X-Request-Id`.
- [ ] AC-8: Given a request, then `http.request` is logged with `method`, `route` (the route template, e.g. `/artifacts/sha256/{hex}`, never the concrete path or query string), `status`, `code` (the problem code, when there is one) and `durationMs`: at `DEBUG` for reads (`GET`, `HEAD` and the public `POST /v1/reports/search`), at `INFO` for writes (uploads, publications and ingests).

**Event catalogue and redaction**
- [ ] AC-9: Given `docs/operations.md`, then it has the event catalogue: every event that `ofc serve` and the `ofc` commands log, with its level and fields, including those of PROJ-4 to PROJ-7 and PROJ-16; a test fails if the code logs an event the catalogue does not list.
- [ ] AC-10: Given a test that runs uploads, publications and ingests with known values (a gateway token, the S3 secret, the database password, the health token, an uploaded body, a report payload, a URL with a query string) and provokes an unexpected error, then no log line of `ofc serve` or the `ofc` commands contains any of these values, except the scheme, host and path of URLs.

**Metrics**
- [ ] AC-11: Given `OFC_METRICS_ENABLED` is not `true` (default), then no management port is opened; given it is `true`, then Prometheus text format is served at `GET /metrics` on the management port `OFC_METRICS_PORT` (default 9464), and the API port answers `404` for `/metrics`.
- [ ] AC-12: Given metrics are on, then they include at least:
  - `ofc_http_requests_total` (`route`, `method`, `status`, `code`) and `ofc_http_request_duration_seconds` (`route`, `method`);
  - `ofc_reports_ingested_total` (`result`: `stored`, `unchanged`, `rejected`; `code`) and `ofc_report_equivocations_total`;
  - `ofc_publications_total` (`artifact_type`: `profile`, `definition`; `result`; `code`);
  - `ofc_uploads_total` (`artifact_type`, `result`, `code`), `ofc_upload_bytes_total` (`artifact_type`) and `ofc_uploads_in_progress`;
  - `ofc_jwks_fetches_total` (`kind`: `gateway`, `issuer`; `result`), `ofc_issuer_jwks_cache_requests_total` (`result`: `hit`, `miss`) and `ofc_issuer_jwks_cache_entries`;
  - `ofc_artifacts_stored_total` (`artifact_type`) and `ofc_blob_store_operations_total` (`operation`, `result`);
  - `ofc_db_pool_connections` (`state`: `active`, `idle`, `pending`) and `ofc_db_query_duration_seconds` (`query`, from a fixed set of query names);
  - the standard JVM and process metrics, including resident memory;
  - `ofc_build_info` (`version`, `commit`).
- [ ] AC-13: Given any metric, then every label value comes from a fixed set (routes, methods, statuses, problem codes, artifact types, results, query names) or the build; no label contains an id, digest, `sub`, publisher label, URL, host or issuer.
- [ ] AC-14: Given a test that scrapes `/metrics`, runs one upload, one publication, one ingest and one refused request, and scrapes again, then the counters changed exactly by what happened.
- [ ] AC-15: Given metrics are on and the management port is already in use, then `ofc serve` does not start and names the port; given metrics are off, the port is never touched.

**Test environment and documentation**
- [ ] AC-16: Given the test environment (`deploy/compose.test.yml`), then the OFC runs with metrics on and the management port published on the runner; the E2E tests check that every log line of the OFC container is a JSON object with `ts`, `level` and `event`, and that `/metrics` answers with `ofc_build_info`; the memory tests of PROJ-4 and PROJ-16 still pass with metrics on.
- [ ] AC-17: Given `docs/operations.md`, then it lists `OFC_LOG_LEVEL`, `OFC_METRICS_ENABLED` and `OFC_METRICS_PORT`, the metrics with their labels, and the requirement that the combined deployment never routes the management port through the gateway.

## Edge Cases
- EC-1: An `X-Request-Id` longer than 128 characters, empty, or with other characters → ignored, a new id is generated and returned.
- EC-2: stdout is closed or blocks → requests keep being answered; no request fails because of logging.
- EC-3: A problem code or route not seen before → it becomes a label value (all of them come from fixed sets in the code), never an error.
- EC-4: A request that ends with a client disconnect during a download → `http.request` with the status sent and `durationMs`; no error event.
- EC-5: A `publisher` `sub` with quotes, backslashes or non-ASCII characters → valid JSON, escaped by the encoder.
- EC-6: `OFC_METRICS_PORT` equal to `PORT` → `ofc serve` exits with code `2`.

## Technical Requirements (optional)
- Logback with a JSON encoder and SLF4J as in `docs/stack.md`; a metrics library of the factory's choice, recorded in `docs/stack.md`, with a small idle footprint.
- Existing events keep their names; their text fields become JSON members.
- `observability.metrics` in `.factory/delivery.json` stays `false`: nothing is deployed from this project (`docs/operations.md`).

## Open Questions
- [ ] _none_

## Product Decisions
- Built after PROJ-6, PROJ-7 and PROJ-16, so that it covers ingest, publication and uploads with dedicated metrics and their events in the catalogue, instead of generic instrumentation only (2026-12-06).
- JSON lines with `ts`, `level`, `event`, `requestId`, `publisher` and typed event fields; the commands log the same to stderr and keep stdout for results (2026-12-06).
- Unexpected errors (`500`) log the full stack trace, accepting that exception messages may contain data, because a `500` without a trace cannot be diagnosed; expected refusals log only their code (2026-12-06).
- `X-Request-Id` is taken over or generated and returned, so that gateway and OFC logs can be matched; `http.request` is `DEBUG` for reads and `INFO` for writes, because reads are public and high-volume and the gateway keeps an access log (2026-12-06).
- The level of `http.request` follows read vs. write, not the HTTP method: the public `POST /v1/reports/search` of PROJ-8 is a read and logs at `DEBUG`; searches stay visible in `ofc_http_requests_total` (answer on #43, 2026-12-07).
- Metrics off by default, on a management port the gateway does not route; labels only from fixed sets, so that cardinality stays bounded and no identity or id leaks into metrics (2026-12-06).
