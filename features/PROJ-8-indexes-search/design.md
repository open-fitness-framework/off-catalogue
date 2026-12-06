# Design: PROJ-8 Indexes and Search API

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- index (new package)
|   +-- StatementKey           the fixed-length keys of a statement: definition id, definition
|   |                          ArtifactRef (id + digest) and the full statement (ArtifactRef + JCS
|   |                          text of the parameters, written by off-core's JCS)
|   +-- ReportIndex            writes the index rows of one report inside PROJ-7's ingest transaction
|   +-- ProfileIndex           writes the index rows of one profile inside PROJ-6's publication
|   |                          transaction
|   +-- IndexBackfill          indexes reports and profiles stored before this feature; run by
|   |                          `ofc migrate` right after the SQL migrations
|   +-- IndexQueries           the SQL of the writes and the backfill, for the EXPLAIN tests
+-- search (new package)
|   +-- ReportSearch           one page of reports for a filter, with statements and matches
|   +-- ReportFilter           the binding, issuer, definition and statement filters (AND)
|   +-- ProfileSearch          one page of profiles for a purpose and/or definition filter
|   +-- ProfileFilter
|   +-- SearchCursor           opaque keyset cursor: storage time + digest of the last item and a
|   |                          fingerprint of the filters
|   +-- ReportItem, ProfileItem, pages, IndexedStatement
|   +-- SearchQueries          the SQL of every search shape, for the EXPLAIN tests
+-- ingest/ReportRecords       calls ReportIndex after a new report row
+-- publication/               DocumentPublication calls ProfileIndex inside the store transaction
+-- db/Migrations              runs IndexBackfill after Flyway
+-- db/migration V7            the index tables and their indexes

off-catalogue-server
+-- SearchRoutes               GET /v1/reports, POST /v1/reports/search, GET /v1/profiles:
|                              parameter and body checks, pages, `next` and `Link`
+-- ProblemCode                new 400 codes for the filters, INVALID_SEARCH (body violations),
|                              PROFILE_NOT_FOUND (404)
+-- cli/ServeCommand           registers the routes
+-- openapi.yaml               three operations, items, problem codes, "results are candidates"

off-catalogue-e2e
+-- SearchE2EIT                AC-21 against the built image: two snapshots, a negative report,
                               a published profile, every search shape and paging with limit=1
```

## B) Data Model

All tables are new, in the existing database, written in the same transaction as the report or
profile they describe. Ids and URIs of any length are found through a SHA-256 key (64 hex), so
that a long value can never break an index; the full value is kept next to it for the answer.

**Report entry** (one row per stored report digest):
- report digest (key), storage time (the report row's `ingestedAt`, as in PROJ-9)
- subject: `assetId`, `representationId`, `snapshotId` (each with its key), `digestKind`, the
  subject digest (algorithm and value)
- `issuer`, `issuedAt`, `validFrom`, `validUntil` (optional), assessment `endedAt`
- the number of distinct statements (for `statementsTruncated`)

**Report statement** (one row per report and distinct statement, EC-1):
- report digest, storage time (copy, so that the statement indexes are ordered by it)
- statement key, ArtifactRef key, definition id key, parameters key
- definition id, digest algorithm and value, the JCS text of the parameters (for the answer)
- position: the index of the first record with this statement (the listed 100 are the first ones)

**Profile entry** (one row per stored profile digest): digest, storage time (the artifact's
`storedAt`), `id`, `version`, `name`, `purpose.id` and its key.

**Profile requirement** (one row per requirement, in order): profile digest, position,
requirement `id`, statement key.

**Profile definition** (one row per distinct ArtifactRef a profile pins): profile digest,
storage time, ArtifactRef key, definition id key, definition id, digest.

Indexes (each "newest stored first, then digest"):
- report entry: by storage time; by asset key, by representation key, by snapshot key, by
  subject digest value, by issuer; each followed by storage time and digest
- report statement: by statement key; by ArtifactRef key; by definition id key (with the
  parameters key included); each followed by storage time and digest; key (report digest,
  statement key) for "does this report have one of these statements" and for the listed statements
- profile entry: by storage time; by purpose key
- profile definition: by definition id key; by ArtifactRef key; key (profile digest, ArtifactRef key)
- profile requirement: key (profile digest, position)

## C) Technical Decisions

- **One rule for matching (AC-4).** A statement is the definition `ArtifactRef` (id, digest
  algorithm, digest value) plus the parameters written with off-core's JCS: exactly what off-core's
  `Jcs.parametersEqual` and `ArtifactRef` equality compare in an evaluation. Its key is the SHA-256 of
  those four parts separated by NUL characters. Records, requirements and searched statements all
  get their key from the same code, so key order and whitespace never matter (EC-2) and another
  digest or other parameters never match (EC-3).
- **Written in the existing transactions (AC-1, AC-2, AC-18).** PROJ-7 writes the report row and,
  only for a new row, the index rows in the same transaction; a refused ingest rolls everything back,
  a re-ingest writes no row and indexes nothing. The ingest already holds the parsed credential from
  off-core's verification; it is passed on, nothing is parsed twice. PROJ-6's publication gets a hook
  inside the store transaction (the same mechanism PROJ-7 uses) that writes the profile rows unless
  the digest has them already. A search that starts after the `201` sees the rows.
- **Backfill in `ofc migrate` (AC-3).** JCS of the parameters cannot be computed faithfully in SQL,
  so migration V7 only creates the tables; `ofc migrate` then reads every report and profile that
  has no index rows yet, parses the stored bytes with off-core (the JWS payload; the profile JSON)
  and writes exactly the rows a live store would write, in batches of 500 with one transaction
  each. It is idempotent (it only looks at documents without rows), runs on every `ofc migrate` and
  never at `serve` start. A stored document off-core can no longer read stops the migration with an
  error naming its digest, instead of silently leaving it out.
- **Search shapes (AC-5 to AC-9, AC-14, AC-20).** Every search reads in the order of an index, so
  a page stops after `limit + 1` rows and memory does not depend on the number of matches (EC-6):
  - a binding or issuer filter drives the search through its report entry index; the other
    filters are checked on the same row, and statement filters as "has a statement row with one
    of these keys" through the report statement key;
  - without binding and issuer filters, a statement list (profile, `POST`) reads, per statement
    key, the newest `limit + 1` reports from the statement index and merges them (at most
    statements × (`limit` + 1) rows, never all matches);
  - a definition filter alone reads the definition, ArtifactRef or statement index and drops the
    repeated report of a report with several matching statements while reading in order;
  - no filter reads the storage-time index.
- **Order and cursor (AC-11).** Newest stored first, then by digest ascending. The cursor is the
  storage time (microseconds) and digest of the last item plus a fingerprint of all filters
  (for `POST`: of the whole body except `limit` and `cursor`), base64url-encoded; a cursor of other
  filters or another body is `400 INVALID_CURSOR`. `next` repeats the filters and the limit;
  `POST` returns `next` as the cursor value to send in the same body.
- **Items (AC-10, AC-17, AC-22).** `id`, `kid` and `equivocation` come from PROJ-7's report row
  (equivocation computed as in the metadata); `digest` is the Digest object, `href` the byte URL.
  `statements` are the first 100 distinct statements of the report (by first record), each with
  `definition` and `parameters` written as stored JCS text; `statementsTruncated` says whether there
  are more (EC-7). No outcome, value, execution status, publisher `sub` or label is ever read.
- **Profiles in report searches (AC-8, EC-4, EC-8).** `profile` + `profileDigest` must name a
  profile the catalogue holds under that id; otherwise `404 PROFILE_NOT_FOUND`. The profile's
  requirement statements are read from its index rows; `matches` lists, in requirement order,
  every requirement whose statement the report has (several requirements pinning one definition
  with different parameters are told apart). For `POST`, `matches` holds the indexes of the
  statements in the body. A held profile without matching reports gives an empty list.
- **Parameters and errors (AC-12, AC-15).** Query values are percent-decoded as UTF-8 with `+` as
  a plus sign (the existing decoder) and compared exactly (EC-5). Each 400 has its own code:
  `INVALID_FILTER` (binding id empty or over 2048 characters), `INVALID_DIGEST`,
  `INVALID_DIGEST_KIND`, `INVALID_ISSUER`, `INVALID_ARTIFACT_ID` (definition, profile),
  `INVALID_PARAMETERS` (not a strict JSON object), `MISSING_PARAMETER` (`digestKind` without
  `digest`, `parameters` or `definitionDigest` without `definition`, `profile` without
  `profileDigest` and the reverse), `INVALID_LIMIT`, `INVALID_CURSOR`; any parameter given twice
  is invalid with the code of that parameter. `POST` bodies are parsed with off-core's strict JSON
  reader and statements with off-core's `Statement` reader; every problem is a violation with
  code, JSON Pointer and message under `400 INVALID_SEARCH`. Unknown members are refused, so that
  a misspelt filter never silently widens a search. Over 256 KiB is `413`, another
  `Content-Type` `415`, as in the publication routes.
- **Public, candidates only (AC-14, AC-19, AC-22).** All three endpoints are public reads;
  `POST /v1/reports/search` is the documented exception to "writes need the gateway token" because
  it writes nothing. The OpenAPI document says that results are candidates for an evaluation, not
  admitted evidence, and that the catalogue never filters by outcome.

## D) Dependencies

None new. off-core (already used) reads the reports, profiles and statements and writes JCS.

## E) Backend Needed?

Yes: five index tables in PostgreSQL, maintained in the ingest and publication transactions, a
backfill in `ofc migrate`, and three public read endpoints.

## F) Operations

- **New dependencies → health check:** none.
- **New state → `state`:** none; new tables in the existing database `db`.
- **New secrets:** none.
- **Configuration:** none.
- **Migration:** `ofc migrate` now also indexes earlier reports and profiles; on a large catalogue
  this takes longer once (noted in `docs/operations.md`).
- **Feature flag:** none (read-only search of what the catalogue already serves).

## Decision Log

- **Decision:** backfill in Java inside `ofc migrate` | **Alternative:** compute the index in the
  SQL migration | **Trade-off:** SQL cannot write off-core's JCS (number formatting, key order by
  UTF-16), so its keys could differ from live ingest; the Java step reuses the same code and stays
  idempotent (2026-12-06)
- **Decision:** SHA-256 keys for ids, URIs and statements | **Alternative:** the values themselves
  in the indexes | **Trade-off:** no length limit can break an index entry and all keys are equally
  small; the full values are stored once more for the answer (2026-12-06)
- **Decision:** per-statement merge for profile and `POST` searches without binding filter |
  **Alternative:** scan all reports newest first and test each | **Trade-off:** bounded work of
  statements × page size even when matches are rare; the binding filter drives instead when given,
  because that is the selective case (one snapshot) (2026-12-06)
- **Decision:** digest ascending as the tie-break | **Alternative:** digest descending |
  **Trade-off:** reads naturally ("then by digest"); the cursor condition needs one extra filter on
  the time equal to the cursor's (2026-12-06)
- **Decision:** unknown members in the `POST` body are refused | **Alternative:** ignore them |
  **Trade-off:** a client with a misspelt filter gets a `400` instead of a broader result
  (2026-12-06)

## Implementation

What was built differs from the design above only in these points:

- **No parallel plans in searches.** Every search transaction sets
  `max_parallel_workers_per_gather = 0`. With parallel workers, PostgreSQL chose a parallel
  sequential scan of `report_entry` for the issuer + statements search at 100,000 reports; without
  them, every search shape uses its index (proven by the `EXPLAIN` tests, which apply the same
  setting).
- **Details per digest.** The details of a page (report entry, statements, profile entry and its
  definitions) are read with a `LATERAL` subquery per digest of the page, fenced with `LIMIT 1` or
  `OFFSET 0`, so the planner cannot switch to a hash join over the whole table.
- **Backfill walks the primary key.** `ofc migrate` walks `report` and `published_version` in
  primary-key pages of 500 and reads the content only for rows that have no index entry yet,
  instead of one anti-join over the whole table.
- **Issuer filter.** `issuer` is checked for length only (1 to 2048 characters, no NUL), not as a
  URI: the stored issuer is compared as text, a value that is not a URI simply matches nothing.
- **`POST` paging.** The `next` member of a `POST /v1/reports/search` answer is the bare cursor;
  the client sends it back as `cursor` in the same body. There is no `Link` header for `POST`.
