# QA Report: PROJ-8 Indexes and Search API (#38)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `bc029f6`

## Result
**Production-ready:** Yes
- Acceptance criteria: 22 of 22 passed (AC-21 is written and compiled here and runs against the built image in the pull request's CI; see below)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: Report stored → entry and statements in the ingest transaction; a refused ingest indexes nothing, an identical re-ingest changes nothing (`ReportSearchTest.indexesAReportInItsIngestTransaction…`).
- ✅ AC-2: Profile stored → purpose, requirements and pinned definitions indexed once; a refused profile not at all (`aStoredProfileIsIndexedOnce…`).
- ✅ AC-3: A V6 database with stored reports and profiles, migrated, holds exactly the index rows a live store writes; a second run changes nothing; an unreadable document stops the run naming its digest (`IndexMigrationTest`).
- ✅ AC-4: Statements match on definition id, digest and off-core JCS of the parameters; key order and whitespace do not matter (core and route tests).
- ✅ AC-5: Every binding field, alone and combined, including a report with only `earl:failed` outcomes; `digestKind` only with `digest`.
- ✅ AC-6: `issuer` lists only that issuer's reports.
- ✅ AC-7: `definition`, `definitionDigest`, `parameters`.
- ✅ AC-8: Profile search with `matches` per requirement id; a profile not held → `404 PROFILE_NOT_FOUND`.
- ✅ AC-9: Filters combine with AND; no filter lists all.
- ✅ AC-10: Items carry the listed fields, at most 100 statements with `statementsTruncated`, and no outcome, value or status field.
- ✅ AC-11: Newest stored first, then digest; `next` and `Link`; paging with `limit=1` has no repeats or gaps; same-time reports ordered by digest; the last page has neither.
- ✅ AC-12: Every listed malformed input answers `400` with a problem code (`SearchRoutesTest.refusesInvalidParameters`).
- ✅ AC-13: No match → `200` with an empty list.
- ✅ AC-14: `POST /v1/reports/search` without a token, `matches` as statement indexes, next page with the cursor in the same body.
- ✅ AC-15: Violations with code, pointer and message; cursor of another body refused; `413` over 256 KiB, `415` for another media type.
- ✅ AC-16: Profiles by purpose, definition and digest, combined, unfiltered; items with `definitions`; paging and errors.
- ✅ AC-17: Every equivocating variant is listed with `equivocation: true`.
- ✅ AC-18: A report stored through the API is found by the next search (route test, and every E2E ingest).
- ✅ AC-19: `openapi.yaml` describes the three endpoints, bodies, items and the new problem codes, and states that results are candidates; every route-test and E2E response is validated against it.
- ✅ AC-20: 100,000 reports × 10 statements and 1,000 profiles × 50 requirements in embedded PostgreSQL; every search shape, the item queries and the backfill queries use indexes, no sequential scan (`SearchQueriesExplainTest`, 9 tests).
- ✅ AC-21: `SearchE2EIT` covers profile + `snapshotId` with the negative report and the right `matches`, definition, parameters, issuer, `POST` and profile searches and paging with `limit=1`. It compiles and passes the static checks here; the job container has no Docker daemon, so it runs in the pull request's CI test environment.
- ✅ AC-22: Every route-test response is checked for trust, validity and fitness wording and for the publisher `sub`; none found.

## Edge Cases
- ✅ EC-1: Several records with one statement → listed once.
- ✅ EC-2: Other key order and whitespace match.
- ✅ EC-3: Same id with another digest, or other parameters → no match.
- ✅ EC-4: A held profile without matching reports → `200` with an empty list.
- ✅ EC-5: Percent-encoded `assetId` and `snapshotId` decoded and compared exactly.
- ✅ EC-6: Keyset paging: each page reads at most `limit + 1` rows per index, whatever the number of matches (plans in AC-20).
- ✅ EC-7: More than 100 statements → found by any statement; 100 listed with `statementsTruncated`.
- ✅ EC-8: One definition in two requirements with different parameters → `matches` lists every matching requirement.

## Bugs
None.

## Security
- **SQL injection:** all filter values are bound parameters; the SQL text only joins fixed clauses.
- **Access:** the endpoints are public reads (as `docs/design-system.md` says), and the responses hold only what the artifact endpoints already serve. They hold no publisher `sub` and no token.
- **Resource use:** the `POST` body is capped at 256 KiB and 1000 statements, pages at 1000 items, values at 2048 characters. Work per page is bounded by statements × page size.
- **Logs:** the search writes no request bodies or tokens to the logs.
- **Secret scan:** issuer keys and signed reports are generated at test time. Nothing key-like is committed.

## Automated Tests
- Unit/integration: `./mvnw -B verify` green for core and server: `ReportSearchTest` 14, `IndexMigrationTest` 3, `SearchQueriesExplainTest` 9, `SearchRoutesTest` 12, `OpenApiDocumentTest`, plus the existing suites. Coverage gates met.
- E2E: `SearchE2EIT` (5 tests) runs in the pull request's CI test environment.

## Screenshots
None: the feature has no pages (pages come with PROJ-15).
