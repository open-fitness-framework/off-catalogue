# PROJ-8: Indexes and Search API

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-6 (profile and definition publication: profiles are stored with their requirements)
- PROJ-7 (report ingest: reports are stored with their issuer, `kid` and equivocation flag)

## User Stories
- As an evaluator or agent (e.g. the OVA request builder) I want the reports about a snapshot that have records for a profile's requirements so that I can build an evaluation request from pinned, retrievable reports.
- As an evaluator I want every report about a snapshot, negative ones included, so that the catalogue never pre-filters evidence for me.
- As a profile author I want to find the reports that use a definition, with or without given parameters, so that I can see which measurements exist before I write requirements.
- As a person looking for a profile I want to find the profiles that serve a purpose or pin a definition so that I can reuse an existing one.

## Out of Scope
- Filters on outcomes, values or execution status; ranking or relevance; any verdict
- Full-text search; a search for definitions; facets and totals
- Time-range filters (the times are returned, not filtered on)
- "Latest version" semantics for profiles
- Hiding withdrawn reports (PROJ-12); pages and the DCAT view (PROJ-15)
- Latency budgets at 1 million reports (PROJ-10); this feature proves its query plans
- Federation with other catalogues

## Acceptance Criteria

**Indexes**
- [ ] AC-1: Given a report is stored (PROJ-7), then in the same transaction its `subject` binding, `issuer`, `issuedAt`, `validFrom`, `validUntil`, assessment `endedAt` and the statements of its records (definition `ArtifactRef` and `parameters`) are indexed; a refused ingest indexes nothing, and an identical re-ingest changes nothing.
- [ ] AC-2: Given a profile is stored (PROJ-6), then in the same transaction its `purpose` id and the statements of its requirements, with the definitions they pin, are indexed.
- [ ] AC-3: Given reports and profiles stored before this feature, then the migration indexes them with the same result as if they had been stored after it.
- [ ] AC-4: Given a record and a requirement or search statement, then they match exactly when the definition `id` and digest are equal and the `parameters` are equal after JCS, the rule off-core's evaluation uses (OFF §10.3); key order and whitespace do not matter.

**`GET /v1/reports`**
- [ ] AC-5: Given any combination of `assetId`, `representationId`, `snapshotId`, `digestKind` (`content`, `manifest`) and `digest` (64 lowercase hex), then the list holds exactly the reports whose `subject` has every given value, including reports whose records are all negative (e.g. only `earl:failed` outcomes or failed executions). `digestKind` is accepted only together with `digest`, because it only says how that digest was computed.
- [ ] AC-6: Given `issuer=<uri>`, then only reports of that issuer are listed.
- [ ] AC-7: Given `definition=<id>`, then only reports with at least one record pinning a definition with that `id` are listed; with `definitionDigest`, only that digest; with `parameters` (a JSON object), only records whose `parameters` match it (AC-4).
- [ ] AC-8: Given `profile=<id>` and `profileDigest=<hex>` of a profile the OFC holds, then only reports with at least one record matching a statement of the profile's requirements are listed, and each has `matches` with the ids of the requirements it has matching records for; given a profile the OFC does not hold, then the answer is `404` with a problem code.
- [ ] AC-9: Given several filters, then all of them must hold (AND); given none, then all reports are listed.
- [ ] AC-10: Given a listed report, then its item has `id`, `digest`, `href`, `issuer`, `kid`, `equivocation`, the full `subject`, `issuedAt`, `validFrom`, `validUntil` (if present), `assessmentEndedAt` and `statements`, the distinct definition and parameters pairs of its records (at most 100, with `statementsTruncated` when there are more); it has no outcome, value, execution status or other field that summarises results.
- [ ] AC-11: Given more items than `limit` (default 100, at most 1000), then the items are ordered newest stored first, then by digest; the page ends with `next` and `Link: <…>; rel="next"` carrying an opaque cursor; following it returns the next page with no item repeated or skipped, and the last page has neither.
- [ ] AC-12: Given a malformed `digest`, a `digestKind` other than `content` or `manifest` or without `digest`, an id or URI value longer than 2048 characters, `parameters` that are not a JSON object or are given without `definition`, `definitionDigest` without `definition`, `profile` without `profileDigest` or the reverse, a parameter given twice, a `limit` outside 1 to 1000, or a cursor that is malformed or belongs to other filters, then the answer is `400` with a problem code.
- [ ] AC-13: Given no report matches, then the answer is `200` with an empty list.

**`POST /v1/reports/search`**
- [ ] AC-14: Given a JSON body (`Content-Type: application/json`, at most 256 KiB) with `statements` (1 to 1000 items, each a definition `ArtifactRef` and a `parameters` object) and optionally the binding fields of AC-5, `issuer`, `limit` and `cursor`, then the answer is like AC-8, with `matches` holding the indexes of the statements each report has matching records for; it needs no token, and the next page is requested by sending the same body with the `cursor` from `next`.
- [ ] AC-15: Given a body that is not a JSON object, a statement that is not a valid `ArtifactRef` and `parameters` object, more than 1000 statements, or a cursor from another body, then `400` with violations (`code`, JSON Pointer, `message`); a body over 256 KiB is `413`, another `Content-Type` is `415`.

**`GET /v1/profiles`**
- [ ] AC-16: Given `purpose=<uri>`, then the profiles whose `purpose.id` equals it are listed; given `definition=<id>` (and optionally `definitionDigest`), then the profiles with a requirement pinning it; filters combine with AND; without filters, all profiles. Each item has `id`, `digest`, `href`, `version`, `name`, `purpose` (with its `id`) and `definitions` (the distinct `ArtifactRef`s its requirements pin); order, paging and errors as in AC-11 to AC-13.

**Equivocation and freshness**
- [ ] AC-17: Given equivocating variants of a report (PROJ-7 AC-13), then each variant that matches is listed, with `equivocation: true`.
- [ ] AC-18: Given an ingest or publication has answered `201`, then a search started afterwards finds it.

**Contract, performance and wording**
- [ ] AC-19: Given `openapi.yaml`, then it describes the three endpoints with every parameter, body, item, response and problem code, and that results are candidates, not admitted evidence; the E2E tests validate every response against it.
- [ ] AC-20: Given at least 100,000 stored reports with 10 statements each and 1,000 profiles in embedded PostgreSQL, then the query plan of every search shape uses indexes and no sequential scan on the report or profile tables: each binding filter alone (`digestKind` only with `digest`), a binding filter with a profile (50 requirements), `issuer`, `definition` with and without digest and parameters, `POST /v1/reports/search` with 50 statements and a binding filter, the unfiltered first page and a page with cursor, and the profile searches.
- [ ] AC-21: Given the E2E tests in the test environment, with reports ingested as in PROJ-7's E2E tests for two snapshots (one report only with failed outcomes) and a profile published as in PROJ-6's, then the search by profile and `snapshotId` returns exactly the reports about that snapshot with matching records, the negative one included, with the right `matches`; and the definition, parameters, issuer, `POST` and profile searches and paging with `limit=1` are covered.
- [ ] AC-22: Given any response of this feature, then no field says or implies validity, trust or fitness, and none contains a publisher `sub`.

## Edge Cases
- EC-1: A report with several records for the same statement → the statement appears once in `statements`, and the report is listed once.
- EC-2: `parameters` with another key order or other whitespace than the records → they match (JCS).
- EC-3: A record pins the same definition `id` as a requirement but another digest, or other parameters → no match for that requirement; the report appears only if another statement matches.
- EC-4: A held profile whose requirements match no report → `200` with an empty list, not `404`.
- EC-5: A `snapshotId` or `assetId` with characters that need percent-encoding → decoded and compared exactly.
- EC-6: 100,000 reports about one snapshot → paged, with memory independent of the number of matches.
- EC-7: A report with more than 100 distinct statements → it is still found by any of them; only the listed `statements` are capped.
- EC-8: A profile pins one definition in several requirements with different parameters → `matches` lists every requirement whose statement a record matches.

## Technical Requirements (optional)
- Indexes are written in the transactions of PROJ-7's ingest and PROJ-6's publication (both name this), so a stored report or profile is never missing from search.
- Statements are compared by definition `ArtifactRef` and the JCS text of `parameters`, written with off-core's JCS.
- `POST /v1/reports/search` is a public read: `docs/design-system.md` lists it as the exception to "writes need the gateway JWT" (updated with this spec).
- Keyset pagination and cursors as in PROJ-4's versions list.

## Open Questions
- [ ] _none_

## Product Decisions
- Searches: reports by snapshot binding, by a profile's requirements, by a list of statements, by definition (with optional parameters) and by issuer; profiles by purpose and by definition. Filters combine with AND; no outcome filters, so negative reports are always returned (2026-12-06).
- Statements match exactly as in off-core's evaluation (definition `ArtifactRef` and JCS-equal parameters), so the catalogue's candidates are exactly the records an evaluator would match (2026-12-06).
- `GET /v1/reports` and `GET /v1/profiles` with bookmarkable parameters, plus a public `POST /v1/reports/search` for any list of statements, so that agents need not publish a profile first; up to 1000 statements per search (2026-12-06).
- Items carry the indexed fields, the statements and, in requirement searches, the matched requirements, never an outcome or verdict; ordered by the time the OFC stored them, because `issuedAt` is set by the issuer (2026-12-06).
- Query plans are proven here with `EXPLAIN` on 100,000 reports; the p95 budgets of the PRD are measured at 1 million reports in PROJ-10 (2026-12-06).
