# QA Report: PROJ-9 Issuer Directory (#34)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `34f3081` (plus this report)

## Result
**Production-ready:** Yes
- Acceptance criteria: 15 of 15 passed (AC-14 locally against the runnable JAR; in the container test environment it runs in the PR's CI)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: an issuer is listed from the transaction that stores its first report; nothing else writes the directory (only `IssuerDirectory.recordReport`, called from the ingest transaction) (`IssuerDirectoryTest.listsAnIssuerFromItsFirstStoredReportWithEveryField`).
- ✅ AC-2: `issuer`, `jwksUrl` (= issuer URI), `firstReportAt`, `lastReportAt` (RFC 3339 UTC with microseconds), `reportCount`, `kids` (`IssuerDirectoryTest`, `IssuerRoutesTest.listsEntriesWithEveryFieldAndNothingElseWithoutAToken`, E2E).
- ✅ AC-3: kids ordered by last use newest first, then `kid`; at most 100; `kidsTruncated` (`…listsThe100MostRecentlyUsedKeys…`, `…ordersKeysWithTheSameLastUseByKid`, route test with 101 keys).
- ✅ AC-4: a new digest updates `lastReportAt` and the `kid`; a re-signed report and an equivocation variant leave `reportCount` unchanged, a new id adds one, an identical re-ingest changes nothing (`…countsOnlyNewIdsAndUpdatesTheLastReportAndTheKid`, E2E re-signed report).
- ✅ AC-5: the same id from two issuers counts once for each (`…countsTheSameIdOnceForEachIssuer`).
- ✅ AC-6: a catalogue at V4 with the same reports, migrated to V5, has exactly the directory that live ingest produced (`IssuerMigrationTest`).
- ✅ AC-7: `200` JSON sorted by issuer URI in byte order, no token needed (route test, E2E checks byte order over the whole directory).
- ✅ AC-8: `limit` default 100, up to 1000; `next` and `Link` carry an opaque cursor; following them repeats and skips nothing; the last page has neither (route test with limit 1 and 4, E2E with `limit=1`).
- ✅ AC-9: `issuer` gives exactly that entry or an empty list; `prefix` lists every issuer starting with the string, in the same order and pages (core and route tests, E2E).
- ✅ AC-10: both filters, an empty, repeated, undecodable or too-long value, an `issuer` that is not an absolute URI, `limit` outside 1–1000, and a cursor that is empty, repeated, malformed or made for other filters → `400` with `CONFLICTING_FILTERS`, `INVALID_ISSUER`, `INVALID_PREFIX`, `INVALID_LIMIT` or `INVALID_CURSOR` (`IssuerRoutesTest.refusesInvalidOrCombinedFiltersLimitsAndCursors`, E2E).
- ✅ AC-11: no match / empty directory → `200` with `{"items":[]}`.
- ✅ AC-12: `openapi.yaml` describes the path, its parameters, `IssuerEntry`/`IssuerKid`/`IssuerPage`, every response and problem code; the description says the directory lists issuers for findability and that being listed implies no trust; route and E2E tests validate every response against it; `OpenApiDocumentTest` checks OpenAPI 3.1 validity and that every problem code is listed.
- ✅ AC-13: on 100,000 reports from 1,000 issuers, every lookup uses an index and no sequential scan: page with and without cursor, `issuer`, `prefix` (bounded and unbounded), the kids of a page (3 and 1,000 issuers), and the update at ingest (id check on `report_variants`, both upserts on their keys) (`IssuerQueriesExplainTest`).
- ✅ AC-14: `IssuersE2EIT` with two test issuers (one with two keys and a re-signed report): entries, `reportCount`, `kids`, the `issuer` and `prefix` filters, paging with `limit=1`, problem codes. Green locally against the runnable JAR; in the container environment it runs in the PR's `delivery` check.
- ✅ AC-15: the entry has exactly the seven fields; no "verified", "trusted" or "valid" wording, no publisher `sub` or label (the directory never reads provenance) (route test, E2E).

## Edge Cases
- ✅ EC-1: four concurrent first ingests of a new issuer (two ids, plus two variants of a third id) → exactly one entry with `reportCount` 3.
- ✅ EC-2: after a rotation the new `kid` is listed first; the old one keeps its last use and moves up again when used.
- ✅ EC-3: 101 keys → the 100 most recently used, `kidsTruncated: true`.
- ✅ EC-4: `?issuer=` and `?prefix=` are percent-decoded once (UTF-8, `+` stays a plus) and compared exactly (`%2520` finds an issuer containing `%20`).
- ✅ EC-5: `prefix=https://` lists every HTTPS issuer and pages as usual.
- ✅ EC-6: a refused ingest (no JWKS, unknown key) leaves the directory unchanged, also for a first-seen issuer.
- ✅ EC-7: the entry stays unchanged when the JWKS disappears; nothing in the directory fetches.

## Bugs
- None open. Found and fixed during the build: PostgreSQL checks the `report_count >= 1` constraint on the proposed row before `ON CONFLICT`, so a "count + 0" upsert failed; the increment now lives in the update clause only.

## Security
- Public read endpoint with no write path; issuers come only from stored reports.
- SQL injection: all values are bound parameters; the prefix becomes a key range computed in Java (no `LIKE` pattern, so `%` and `_` have no special meaning).
- Index safety: issuers are printable ASCII of at most 2048 characters (off-core URI rule, PROJ-7 length limit), within PostgreSQL's index entry limit; a 2048-character issuer is tested. A `kid` of any length is indexed by its SHA-256 (10,000-character `kid` tested).
- Inputs PostgreSQL cannot hold (a NUL in `prefix`) give an empty list, not an error. The cursor is validated (version, filter fingerprint, UTF-8, non-empty).
- No logs added; no tokens, keys or query strings logged. No publisher data in responses.
- No keys committed: E2E issuer keys and the test CA are generated at test time.

## Automated Tests
- Unit/integration: `IssuerFilterTest` (4), `IssuerDirectoryTest` (14), `IssuerMigrationTest` (2), `IssuerQueriesExplainTest` (5), `IssuerRoutesTest` (9); `OpenApiDocumentTest`, `OfcTest` and `GatewayServeTest` adjusted. `./mvnw -B verify` green with coverage gates.
- E2E: `IssuersE2EIT` (4) plus `ReportIngestE2EIT`, `PublisherE2EIT`, `UploadE2EIT`: 24 tests green against the runnable JAR.

## Screenshots
- None: API only, no pages changed.
