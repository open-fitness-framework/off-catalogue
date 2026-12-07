# QA Report: PROJ-13 Application Observability (#43)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** the head of branch `factory/43` (see the PR)

## Result
**Production-ready:** Yes, provided the CI E2E run (AC-16) is green; the factory container has no Docker daemon, so the E2E tests against the image run only in the PR's CI.
- Acceptance criteria: 16 of 17 passed locally, AC-16 written and checked statically, runs in CI
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one found during QA and fixed, see below)

## Acceptance Criteria
- ✅ AC-1: `ofc serve` writes one JSON object per line with `ts` (UTC, milliseconds), `level`, `event` and typed fields (`JsonLineEncoderTest`, `ObservabilityTest`; seen in the JAR's real output: `{"ts":"2026-12-07T09:22:26.477Z","level":"INFO","event":"server.started","port":18080,"blobStore":"file","metricsPort":19464}`).
- ✅ AC-2: the commands log to stderr and keep stdout for results (`LogSettingsTest`; by hand: `ofc version` prints only its line on stdout, `ofc migrate` without a database prints nothing on stdout).
- ✅ AC-3: every line of a request has `requestId`; after an accepted gateway token, every line has `publisher` (`ObservabilityTest.writesAreLoggedAtInfoAndEveryLineCarriesRequestIdAndPublisher`, also checked for `artifact.stored` from the core).
- ✅ AC-4: an unexpected error (`500 INTERNAL_ERROR`) logs `request.failed` with `error` and the full `stackTrace`; refusals log their `code` and no trace (`ObservabilityTest`).
- ✅ AC-5: library lines only from `WARN`, as `library.log` with `logger` and `message` (`JsonLineEncoderTest`, `LogSettingsTest`).
- ✅ AC-6: `OFC_LOG_LEVEL` (`ERROR`, `WARN`, `INFO`, `DEBUG`, default `INFO`); any other value exits with `2` (`MetricsServeTest`, `LogSettingsTest`; by hand: `OFC_LOG_LEVEL=LOUD ofc serve` → `exit=2`).
- ✅ AC-7: a valid `X-Request-Id` (1–128 of `[A-Za-z0-9._-]`) is taken over and returned, otherwise one is generated (`ObservabilityTest`, by hand with curl).
- ✅ AC-8: `http.request` with `method`, route template, `status`, `code`, `durationMs`; `DEBUG` for `GET`, `HEAD` and `POST /v1/reports/search`, `INFO` for the four writes (answer on #43); no path or query string (`ObservabilityTest`).
- ✅ AC-9: event catalogue in `docs/operations.md`; `EventCatalogueTest` fails for an event in the code that the catalogue lacks (and for a listed event that is no longer logged); `RedactionTest` also checks every event written at run time against it.
- ✅ AC-10: `RedactionTest` (gateway token, upload bodies, a publication, report payloads, query strings, an issuer URL with a query string, an unexpected error) and `ServeRedactionTest` (`ofc serve` with known database password, S3 secret, health token and gateway token): none of the values appears in any line; URLs appear as scheme, host and path only.
- ✅ AC-11: without `OFC_METRICS_ENABLED=true` no port is opened (a taken port is not touched); with it, `/metrics` in Prometheus text format on `OFC_METRICS_PORT`; the API port answers `404` (`MetricsServeTest`, by hand).
- ✅ AC-12: all listed metrics present (`MetricsCountersTest`, `MetricsServeTest`: `ofc_build_info`, pool gauges, JVM and process metrics including `process_resident_memory_bytes`).
- ✅ AC-13: labels only from fixed sets; a scrape after requests with ids, digests, `sub`s, issuer URLs and query strings contains none of them (`MetricsCountersTest.labelsHoldNoIdDigestSubUrlOrIssuer`).
- ✅ AC-14: scrape, one upload, one publication, one ingest, one refused request, scrape: the counters changed exactly by that (`MetricsCountersTest.countersChangeExactlyByWhatHappened`).
- ✅ AC-15: a management port in use stops `ofc serve` with exit code `2` and names the port (`MetricsServeTest`).
- ⏳ AC-16: `deploy/compose.test.yml` runs the OFC with metrics on and publishes port 9464; `ObservabilityE2EIT` checks every log line of the OFC container, `/metrics` with `ofc_build_info`, and the request id. The memory tests of PROJ-4 and PROJ-16 (`ContainersE2EIT`) run in the same environment, now with metrics on. Checked locally: compose file valid (`docker compose config`), E2E tests compile; they run in the PR's CI.
- ✅ AC-17: `docs/operations.md` lists the three settings, every metric with its labels, and the requirement that the management port is never routed through the gateway.

## Edge Cases
- ✅ EC-1: too long, empty and invalid ids are replaced by a new one (`ObservabilityTest`, `LogSettingsTest`).
- ✅ EC-2: by hand with the built JAR at `OFC_LOG_LEVEL=DEBUG`: stdout closed → 300 of 300 requests answered; stdout a pipe nobody reads (blocked) → 3,000 of 3,000 requests answered in 31 s (the queue drops lines instead of blocking).
- ✅ EC-3: route, method, status and code labels are created on first use from fixed sets; an unknown path is `unmatched`, an unknown method `OTHER` (`ObservabilityTest`).
- ✅ EC-4: a client that disconnects during a 4 MiB download → `http.request` with status `200` and `durationMs`, no error event (`ObservabilityTest`).
- ✅ EC-5: a `sub` with quotes, a backslash and non-ASCII characters is valid JSON and reads back exactly (`ObservabilityTest`, `JsonLineEncoderTest`).
- ✅ EC-6: `OFC_METRICS_PORT` equal to `PORT` → exit `2` (`MetricsServeTest`).

## Bugs
- Found and fixed during QA: `ofc version` printed Logback's own status messages on stdout, because Logback reports a warning for the appender that the commands do not use. Fixed by switching Logback's status output off (`NopStatusListener`); checked with the rebuilt JAR.

## Security
- No findings. Tokens, bodies, payloads, query strings and the configured secrets do not reach the logs (AC-10 tests). Metric labels carry no identity (AC-13). The management port has no authentication by design (spec: out of scope); `docs/operations.md` requires that the combined deployment never routes it through the gateway, and it is off by default.
- Accepted by the spec: the `stackTrace` of an unexpected error may contain exception messages.

## Automated Tests
- Unit and integration (factory container): `./mvnw -B verify` green, including Spotless, Error Prone + NullAway, ArchUnit and the JaCoCo gates. New: `JsonLineEncoderTest`, `LogSettingsTest`, `ObservabilityTest`, `MetricsCountersTest`, `MetricsServeTest`, `RedactionTest`, `ServeRedactionTest`, `EventCatalogueTest`, `MeteredBlobStoreTest`, `JdbisTest`; existing log assertions moved to the typed events.
- E2E: `ObservabilityE2EIT` (new), runs in CI against the image.

## Screenshots
None: PROJ-13 changes no page.
