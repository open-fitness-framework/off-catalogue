# PROJ-9: Issuer Directory

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-7 (report ingest: stores each report with its `issuer`, `id` and `kid` in one transaction)

## User Stories
- As an evaluator or trust policy owner I want to see which issuers have reports in the catalogue and where they publish their keys so that I can look up and confirm their keys out of band before I pin them.
- As an agent (e.g. the OVA request builder) I want to list issuers, or find one by its URI, so that I can tell which issuers the catalogue knows.
- As a person browsing the catalogue I want to see when an issuer's reports arrived and which keys they were signed with so that I notice key rotations.

## Out of Scope
- Registering, editing or removing issuers; display names, homepages or descriptions of issuers
- Copies of keys or JWKS documents (the entry links to the issuer's JWKS)
- Equivocation counts or any other per-issuer flag or score
- The reports of an issuer (search, PROJ-8); pages and the DCAT view (PROJ-15)
- Effects of withdrawal and legal deletion on the directory (PROJ-12)
- Sorting other than by issuer URI

## Acceptance Criteria

**Entries**
- [ ] AC-1: Given a report is stored by PROJ-7 whose `issuer` the directory does not list, then the directory lists that issuer from the same transaction on; nothing else creates, changes or removes an entry.
- [ ] AC-2: Given an issuer in the directory, then its entry has `issuer` (the URI), `jwksUrl` (the issuer URI, where PROJ-7 fetches its keys), `firstReportAt` and `lastReportAt` (when its first and its newest report digest were stored, RFC 3339 UTC), `reportCount` (the number of distinct report `id`s stored for it) and `kids`.
- [ ] AC-3: Given `kids`, then each item has `kid`, `firstReportAt` and `lastReportAt` (when the first and the newest report digest signed with it were stored), ordered by `lastReportAt` newest first, then by `kid`; at most 100 items, and `kidsTruncated` is `true` when the issuer has used more keys.
- [ ] AC-4: Given a new report digest of a listed issuer is stored, then `lastReportAt` and the `kid` item are updated, and `reportCount` grows by one only if the report `id` is new for this issuer: a re-signed report or another variant under the same `id` (PROJ-7 AC-3, AC-13) does not change it. An identical re-ingest (PROJ-7 AC-2) changes nothing.
- [ ] AC-5: Given reports with the same `id` from two issuers (PROJ-7 AC-15), then the `id` counts once for each of them.
- [ ] AC-6: Given reports stored before this feature, then the migration fills the directory from them, with the same values as if they had been ingested after it.

**Endpoint: `GET /v1/issuers`**
- [ ] AC-7: Given issuers in the directory, then `GET /v1/issuers` answers `200` JSON with the entries sorted by issuer URI in byte order; it needs no token.
- [ ] AC-8: Given more entries than `limit` (default 100, at most 1000), then the page ends with a `next` field and a `Link: <…>; rel="next"` header carrying an opaque cursor; following it returns the next page with no entry repeated or skipped, and the last page has neither.
- [ ] AC-9: Given `issuer=<uri>`, then the list holds exactly that issuer's entry, or is empty if the directory does not list it; given `prefix=<string>`, then the list holds every issuer whose URI starts with that string, in the same order and with the same pages.
- [ ] AC-10: Given both `issuer` and `prefix`, either of them empty, given twice or longer than 2048 characters, an `issuer` that is not an absolute URI, a `limit` outside 1 to 1000, or a cursor that is malformed or belongs to other filters, then the answer is `400` with a problem code.
- [ ] AC-11: Given no issuer matches (or none is listed yet), then the answer is `200` with an empty list.

**Contract, performance and wording**
- [ ] AC-12: Given `openapi.yaml`, then it describes `GET /v1/issuers` with its parameters, the entry, every response and problem code, and its description says that the directory lists issuers for findability and that being listed implies no trust; the E2E tests validate every response against it.
- [ ] AC-13: Given at least 100,000 stored reports from at least 1,000 issuers in embedded PostgreSQL, then the query plan of every lookup this feature adds (a page by URI with and without cursor, the `issuer` and `prefix` filters, the `kids` of an issuer, the update at ingest) uses an index and no sequential scan.
- [ ] AC-14: Given the E2E tests in the test environment, with two test issuers as in PROJ-7's E2E tests, then they ingest reports of both (one of them with two keys and a re-signed report) and check the entries, `reportCount`, `kids`, the `issuer` and `prefix` filters and paging with `limit=1`.
- [ ] AC-15: Given any response of this feature, then it contains no field that says or implies validity, trust or fitness (no "verified", "trusted", "valid"), and no publisher `sub` or label.

## Edge Cases
- EC-1: Two reports of an issuer the directory does not list yet are stored at the same time → exactly one entry, with `reportCount` 2 if their `id`s differ.
- EC-2: An issuer rotates its keys → the new `kid` appears first in `kids`; the old one stays with its last use.
- EC-3: An issuer has used more than 100 keys → the 100 most recently used are listed, `kidsTruncated` is `true`.
- EC-4: An issuer URI with characters that need percent-encoding in `?issuer=` or `?prefix=` → the decoded value is compared exactly.
- EC-5: `prefix=https://` → every HTTPS issuer, paged as usual.
- EC-6: A report ingest that is refused (PROJ-7) → the directory is unchanged, also for an issuer seen for the first time.
- EC-7: An issuer whose JWKS later becomes unreachable or disappears → its entry stays unchanged; the directory records only stored reports.

## Technical Requirements (optional)
- The directory is updated in the transaction that stores the report (PROJ-7 technical requirements), so it never lists an issuer without a stored report.
- `reportCount`, `firstReportAt`, `lastReportAt` and the `kids` are kept up to date at ingest; a request reads them and counts nothing.
- Keyset pagination and the cursor work as in PROJ-4's versions list.

## Open Questions
- [ ] _none_

## Product Decisions
- Issuers come only from stored reports: an entry appears with the first report the OFC checked against the issuer's published JWKS. No registration or editing, so the directory needs no write path and being listed cannot be claimed (2026-12-06).
- An entry shows observed facts: the URI, the JWKS link, first and last report time, the keys used with their first and last use, and the number of distinct report ids. No key copies, no equivocation counts, no flags, because they would read like a reputation (2026-12-06).
- `reportCount` counts distinct report `id`s per issuer, so re-signed copies and equivocation variants do not inflate it. It is an attribute of the entry kept up to date at ingest, not a total of a list: the rule "no exact total counts" (`docs/stack.md`, `docs/design-system.md`) is about list responses and still holds for `GET /v1/issuers` (2026-12-06).
- One public endpoint, `GET /v1/issuers`, sorted by URI with keyset pages and the filters `issuer` (exact) and `prefix` (2026-12-06).
