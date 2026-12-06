# Design: PROJ-9 Issuer Directory

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- issuer (new package)
|   +-- IssuerDirectory        reads one page of entries with their kids; records a stored report
|   |                          inside the ingest transaction
|   +-- IssuerFilter           all issuers, one exact issuer, or every issuer with a prefix
|   +-- IssuerCursor           the opaque cursor: last issuer of the page + fingerprint of the filter
|   +-- IssuerEntry, KidUse,   what a request reads
|   |   IssuerPage
|   +-- IssuerQueries          the SQL in one place, so the EXPLAIN tests run exactly these statements
+-- ingest/ReportRecords       after a new report row: hands issuer, id, kid and time to the directory
+-- db/migration V5            the two directory tables, their indexes, the fill from earlier reports

off-catalogue-server
+-- IssuerRoutes               GET /v1/issuers: parameter checks, page, `next` and `Link`
+-- ProblemCode                INVALID_ISSUER, INVALID_PREFIX, CONFLICTING_FILTERS (all 400)
+-- cli/ServeCommand           registers the routes
+-- openapi.yaml               the path, the entry, the problem codes, the "no trust" note

off-catalogue-e2e
+-- IssuersE2EIT               AC-14 against the built image with two test issuers
```

## B) Data Model

**Issuer entry** (new, one row per issuer):
- issuer URI (key, exact string, sorted in byte order)
- first report at, last report at (storage time of the first and the newest report digest)
- report count (distinct report ids of this issuer)

**Issuer key use** (new, one row per issuer + `kid`):
- issuer URI, the `kid`, and a fixed-length key of the `kid` (SHA-256), so that a long `kid` can never break an index
- first report at, last report at (first and newest report digest signed with this `kid`)

`jwksUrl` is the issuer URI itself (that is where PROJ-7 fetches the keys); it is not stored twice.

Indexes:
- entry by issuer URI (the key): pages, the `issuer` filter, the `prefix` filter as a range of the key, the update at ingest;
- key use by issuer URI and key of the `kid` (the key): the update at ingest;
- key use by issuer URI and last use, newest first: the 100 most recently used keys of an issuer.
- The "is this id new for the issuer" check at ingest uses PROJ-7's existing index on the series key (issuer + id).

Issuer URIs fit into an ordinary index: off-core accepts only printable ASCII in a URI and PROJ-7 refuses issuers longer than 2048 characters before anything is stored, so an issuer is at most 2048 bytes, below PostgreSQL's index entry limit (about 2,700 bytes). A test stores an issuer of exactly 2048 characters.

Stored in: PostgreSQL (existing database `db`), written in the transaction that stores the report.

## C) Technical Decisions

- **Maintained at ingest, never counted at read (technical requirements).** Inside PROJ-7's write transaction, right after a new report row is written (and only then: an identical re-ingest or a lost race writes no row and changes nothing, AC-4), the directory:
  1. checks whether the series (issuer + id) holds another digest; if not, the id is new for this issuer;
  2. inserts the entry or updates it: first time = earliest, last time = latest, count + 1 only for a new id;
  3. inserts or updates the key use of the `kid` the same way.
  A refused ingest rolls back the whole transaction, so the directory never lists an issuer without a stored report (AC-1, EC-6).
- **Concurrency (EC-1, AC-4).** Two ingests of the same issuer + id are already serialised by PROJ-7's advisory lock on the series, so the second one sees the first and does not count the id again. Two first reports of a new issuer with different ids meet at the entry's key: the database's insert-or-update makes the second one wait and then update, so there is exactly one entry with count 2. Locks are always taken in the same order (series, entry, key use), so ingests cannot deadlock each other.
- **Distinct ids per issuer (AC-4, AC-5).** The id check uses the series key of PROJ-7, which already combines issuer and id: the same id from two issuers counts once for each; a re-signed report or an equivocation variant under the same id is not new.
- **Times.** Both times come from the report row's storage time (PROJ-7 `ingested_at`, microseconds, UTC), so the migration fill and live ingest give the same values (AC-6). Times are written as RFC 3339 UTC in the answer, as in the versions list.
- **Migration fill (AC-6).** Migration V5 creates the tables and fills them from the report table in one statement each (earliest and latest time, distinct ids, per issuer and per issuer + `kid`). It runs once with `ofc migrate`.
- **Page (AC-7, AC-8).** Entries sorted by issuer URI in byte order (the database's "C" collation compares UTF-8 bytes), `limit` 1–1000 (default 100). One more entry than asked is read to know whether a next page exists. The cursor is the last issuer of the page plus a fingerprint of the filter, base64url-encoded; the next page starts strictly after that issuer. Like PROJ-4's versions list: `next` in the body and `Link: <…>; rel="next"`, both only when there is a next page; the URL repeats the filter and the limit.
- **Filters (AC-9, EC-4, EC-5).** `issuer=` is compared exactly with the key. `prefix=` becomes a key range: from the prefix up to (excluding) the prefix with its last character raised by one, which in byte order holds exactly the strings that start with the prefix; it pages like the unfiltered list. Parameters are percent-decoded as UTF-8 (the same decoder as the versions list, `+` stays a plus) and compared exactly. A prefix containing a character no stored issuer can contain (a NUL) simply finds nothing.
- **Kids (AC-3, EC-2, EC-3).** For all entries of a page in one query: per issuer the 101 most recently used keys (last use newest first, then `kid`); 100 are listed and `kidsTruncated` is `true` if there was a 101st.
- **Errors (AC-10).** In this order: `issuer` and `prefix` both given → `CONFLICTING_FILTERS`; `issuer` repeated, empty, not decodable, longer than 2048 characters or not an absolute URI (off-core's URI rule, the same the ingest applies) → `INVALID_ISSUER`; `prefix` repeated, empty, not decodable or longer than 2048 characters → `INVALID_PREFIX`; `limit` → `INVALID_LIMIT`; a cursor that is repeated, empty, malformed or made for another filter → `INVALID_CURSOR`. All `400` problem details.
- **Public, no trust wording (AC-7, AC-12, AC-15).** No token. The entry has only `issuer`, `jwksUrl`, `firstReportAt`, `lastReportAt`, `reportCount`, `kids`, `kidsTruncated`; nothing about validity or trust and no publisher `sub` or label (the directory never reads provenance). The OpenAPI description says the directory lists issuers for findability and that being listed implies no trust.

## D) Dependencies

None new. off-core's URI rule (already a dependency of the core) checks the `issuer` filter.

## E) Backend Needed?

Yes: two tables in PostgreSQL, maintained in the ingest transaction, and a public read endpoint.

## F) Operations

- **New dependencies → health check:** none.
- **New state → `state`:** none; two tables in the existing database `db`.
- **New secrets:** none.
- **Configuration:** none.
- **Pipeline:** no change; the E2E tests run in the existing test environment with PROJ-7's test issuer server.
- **Feature flag:** none (a read-only public list of facts the catalogue already serves per report).

## Decision Log

- **Decision:** counters and times kept up to date at ingest | **Alternative:** count from the report table on every request | **Trade-off:** one row lock per issuer during an ingest (ingests of one issuer queue briefly); a request reads and counts nothing, as the spec requires (2026-12-06)
- **Decision:** the issuer URI itself as the key | **Alternative:** a hashed issuer key as in PROJ-7's series | **Trade-off:** the sort by URI and the prefix range need the real URI in the index; its length is safe because the ingest limits issuers to 2048 ASCII characters (2026-12-06)
- **Decision:** a hashed key for the `kid` | **Alternative:** the `kid` in the index | **Trade-off:** a `kid` has no length limit of its own; ties on the same last-use time are ordered by `kid` after the index read (2026-12-06)
- **Decision:** prefix as a key range computed in the application | **Alternative:** `LIKE 'prefix%'` | **Trade-off:** no escaping of `%` and `_`, and the index range is used also with prepared statements (2026-12-06)
- **Decision:** kids of a whole page in one query | **Alternative:** one query per entry | **Trade-off:** a slightly bigger statement; a page of 1,000 entries costs one round trip instead of 1,000 (2026-12-06)

## Implementation

- **Core:** new package `issuer` (`IssuerDirectory` with `page` and `recordReport`, `IssuerFilter`, `IssuerCursor`, `IssuerEntry`, `KidUse`, `IssuerPage`, `InvalidIssuerCursorException`, SQL in `IssuerQueries`). `ReportRecords.insert` calls `IssuerDirectory.recordReport` right after a new report row, inside the store's transaction and under PROJ-7's series lock. Migration `V5__issuer_directory.sql`: tables `issuer_entry` (key: issuer) and `issuer_kid` (key: issuer + SHA-256 of the `kid`), index `issuer_kid_recent` (issuer, last use newest first), and the fill from the report table.
- **Server:** `IssuerRoutes` (`GET /v1/issuers`), registered in `ofc serve`; problem codes `CONFLICTING_FILTERS`, `INVALID_ISSUER`, `INVALID_PREFIX` (400); `openapi.yaml` with the `issuers` tag, the path, `IssuerPage`, `IssuerEntry`, `IssuerKid` and the note that being listed implies no trust.
- **Tests:** `IssuerDirectoryTest` (ingest-maintained values, concurrency, refusals, pages, filters, cursors, 2048-character issuer and a 10,000-character `kid`), `IssuerFilterTest`, `IssuerMigrationTest` (a V4 catalogue migrated to V5 equals live ingest), `IssuerQueriesExplainTest` (100,000 reports, 1,000 issuers), `IssuerRoutesTest` (HTTP, OpenAPI contract, every 400), `IssuersE2EIT` (AC-14).
- **Deviations from the plan:**
  - PostgreSQL checks the `CHECK` constraints of the proposed row before it resolves an `ON CONFLICT`, so the entry is always inserted with count 1, and the increment (1 for a new id, 0 otherwise) is applied only in the update clause.
  - The "id is new" check counts another digest in the series (issuer + id), so it runs after the new row is written and uses PROJ-7's `report_variants` index.
  - A cursor is also accepted with the `issuer` filter if it was made for exactly that filter. Such a cursor is never handed out (the list has at most one entry); a crafted one simply finds nothing after it.
- **Verified locally:** `./mvnw -B verify` green (core 239, server 198 tests, coverage gates met). `IssuersE2EIT`, `ReportIngestE2EIT`, `PublisherE2EIT` and `UploadE2EIT` (24 tests) ran green against the runnable JAR (`-Xmx160m`) with PostgreSQL 19, the file blob store, the test gateway and the issuer HTTPS server with the CA from `deploy/test-tls.sh`. The container test environment runs in the PR's CI.
