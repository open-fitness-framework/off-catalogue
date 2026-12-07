# Design: PROJ-12 Withdrawal and Legal Deletion

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- store/Withdrawals              withdraw / reinstate a digest: who may (first publisher for
|                                  reports and evidence, owner of every id otherwise), the
|                                  withdrawal record and the "withdrawn" mark on the search rows,
|                                  in one transaction
+-- store/LegalDeletion            delete a digest for a legal reason: tombstone + erase every
|                                  database record in one transaction, then the bytes from the
|                                  blob store; lift a deletion (remove the tombstone)
+-- store/Tombstone                digest, artifact type, deletion time, reason category
+-- store/ArtifactStore            tombstone check before any byte is written and again inside the
|                                  write transaction (refused as "deleted"); withdrawal time in the
|                                  metadata and the versions list
+-- store/BlobStore                new: remove an object with every version
|   +-- S3BlobStore                lists every version and delete marker of the key and deletes
|   |                              each one, bypassing governance retention; uploads now carry a
|   |                              Content-MD5 so that they also work on an object-lock bucket
|   +-- FileBlobStore              deletes the file
+-- issuer/IssuerDirectory         new: recalculate one issuer after a report row is erased
+-- publication/DocumentPublication  new profiles pinning a withdrawn definition are refused
+-- search/ReportSearch, ProfileSearch  "withdrawn excluded" (default) or "included"; each listed
|                                  item carries its withdrawal time; a deleted profile as filter
|                                  answers "deleted"
+-- db/migration/V8                withdrawal table, tombstone table, withdrawal mark on the search
                                   rows, two indexes for the issuer recalculation

off-catalogue-server
+-- WithdrawalRoutes               PUT / DELETE /v1/artifacts/sha256/{hex}/withdrawal
+-- ArtifactRoutes                 410 ARTIFACT_DELETED for bytes, metadata, resolution;
|                                  withdrawnAt in metadata and versions
+-- SearchRoutes                   the withdrawn parameter / body member
+-- Upload-, Publication-, ReportRoutes  409 ARTIFACT_DELETED; 422 DEFINITION_WITHDRAWN
+-- Problems / ProblemException    a problem may carry extra members (deletedAt, reason) and a
|                                  status of its own (ARTIFACT_DELETED is 410 on reads, 409 on writes)
+-- cli/ArtifactCommand            ofc artifact delete --digest --reason, ofc artifact lift-deletion
+-- openapi.yaml                   the new endpoints, parameter, fields, answers and codes

off-catalogue-e2e
+-- WithdrawalDeletionE2EIT        AC-22 against the built image, deletion from a MinIO bucket with
                                   versioning and object lock in governance mode
deploy/compose.test.yml            the test bucket is created with object lock (governance, 1 day)
docs/operations.md                 runbooks "Legal deletion" and "Lifting a legal deletion"
```

## B) Data Model

**Withdrawal record** (new table, one row per withdrawn digest): the digest and the time it was withdrawn. Reinstating deletes the row; withdrawing again keeps the first time (AC-1).

**Withdrawal mark on the search rows**: the report and profile search rows (report entry, its statements, profile entry, its definitions) get a "withdrawn at" column. It is a copy of the withdrawal record, written in the same transaction, so that a search filters on the rows it already reads in index order and needs no extra lookup per row.

**Tombstone** (new table, one row per deleted digest): digest, artifact type, deletion time, reason category (`personal-data`, `copyright`, `illegal-content`, `court-order`, `other`). Nothing else: no ids, no publisher, no note.

**What a deletion erases**, in one transaction with writing the tombstone:
- the artifact row (and with it the bytes of reports, profiles and definitions, which live in it);
- every id + digest pair and its provenance, the provenance of the digest, the withdrawal record;
- the version record of a profile or definition (the id + version becomes free);
- the report row and its search rows; the profile's search rows;
- a report id with no digest left under it. Owned ids stay with their owner, even when empty.

**Issuer directory after a report is erased**: the issuer's report count goes down by one if no other digest of the same issuer + id remains; first and last report time are read again from the remaining reports of the issuer; the key's first and last use from the remaining reports with that key; a key without reports is removed, an issuer without reports is removed. Two new indexes on the report table (issuer + time, and issuer + key + time) make each of these a short index lookup. Equivocation is computed when read, so it follows automatically.

Stored in: PostgreSQL (all of the above), the blob store (only the removal of the bytes).

## C) Technical Decisions

- **The tombstone wins every race.** Storing a digest and deleting it take the same per-digest lock in PostgreSQL. The store checks the tombstone inside its transaction; the deletion writes the tombstone and erases the rows inside its own. Whatever runs second sees the first: either the store is refused (`409`), or it commits and the deletion erases it right after (EC-12).
- **The blob store is cleaned after the database commits.** If S3 fails, the tombstone is already in place, every read answers `410` and every store `409`; the command exits `3`, and running it again erases what is left (AC-17). Running it again is always safe: every step only removes what is still there.
- **Blob uploads check the tombstone before writing bytes**, so refused bytes never reach the bucket. In the narrow case where a deletion happens between that check and the upload, the store is refused in its transaction and the bytes may stay in the bucket unreferenced; running the deletion again removes them (documented in the runbook).
- **S3 deletion removes every version**: the command lists all versions and delete markers of the one key and deletes each with "bypass governance retention". A bucket without versioning has one version and is handled the same way (EC-11). A credential without that right fails with exit code `3` and the tombstone in place.
- **Uploads send a Content-MD5.** A bucket with object lock refuses uploads without one. The recommended production bucket (versioning, governance-mode object lock) and the test bucket need it. The MD5 is computed from the temporary file the upload is in anyway.
- **One credential setting, two credentials.** The deletion command reads the same `OFC_S3_*` settings as `ofc serve`; the operator runs it with a credential that may delete object versions and bypass governance retention, and never gives that credential to `ofc serve`. No new secret name (this closes the "Open for PROJ-12" note in `docs/operations.md`).
- **Withdrawn items are hidden by a condition on the scanned index rows**, not by a join. The plans of PROJ-8 stay the same; a page reads at most a few more rows (with a tenth withdrawn, about a tenth more).
- **The cursor carries the withdrawn choice** (it is part of the filter fingerprint), so a cursor of the other choice is refused (`400 INVALID_CURSOR`); cursors made before this feature stay valid for the default.
- **A withdrawn definition is refused in new profiles only.** The check runs after "unresolved definition" and before the off-core requirement check; an identical re-publish of a stored profile skips it and answers `200`.
- **`ARTIFACT_DELETED` is one code with two statuses**: `410` when reading (bytes, metadata, resolution under any id, the withdrawal endpoints, the `profile` filter) and `409` when storing. Both carry `deletedAt` and `reason`. The checks for reads run only when the digest is not found, so the normal read path costs nothing extra.
- **Who may withdraw** is decided from what is recorded: the first publisher's `sub` for reports and evidence; for other types the owner of every id the digest is held under (an id without owner, or a digest without provenance, means nobody may). No response ever contains a `sub`.
- **Events** are logged as `artifact.withdrawn`, `artifact.reinstated` (only when something changed), `artifact.deleted` and `artifact.deletion_lifted`. PROJ-13's event catalogue does not exist yet; PROJ-13 adds these four when it is merged after this feature.

## D) Dependencies

- No new packages (the AWS SDK's S3 client already has version listing and deletion).

## E) Backend Needed?

Yes: two endpoints, database tables, search changes and two operator commands.

## F) Operations

- **New dependencies → health check:** none.
- **New state → `state`:** none; two new tables in the existing database.
- **New secrets (names only):** none. The deletion command uses `OFC_S3_ACCESS_KEY_ID` and `OFC_S3_SECRET_ACCESS_KEY_FILE` with a stronger credential, provided only when the command runs.
- **Feature flag:** none (an operator command and two endpoints behind the existing gateway).
- **Test environment:** the MinIO test bucket is created with object lock (which turns on versioning) and a default governance retention of one day, so that every E2E test uploads into the kind of bucket production should use, and the deletion test proves that every version disappears.

## Decision Log
- **Decision:** withdrawal mark copied onto the search rows | **Alternative:** a "not exists in the withdrawal table" condition in every search | **Trade-off:** a few more rows updated per withdrawal, in exchange for unchanged, predictable query plans at 1M reports (2026-12-07)
- **Decision:** same per-digest lock for store and deletion | **Alternative:** rely on the tombstone's unique key only | **Trade-off:** a store of one digest waits for a running deletion of the same digest; no store can slip in between the deletion's steps (2026-12-07)
- **Decision:** the test bucket itself has object lock | **Alternative:** a separate locked bucket only for the deletion test | **Trade-off:** all E2E uploads now go through object lock; the OFC must send Content-MD5, which production with the recommended bucket needs anyway (2026-12-07)
- **Decision:** two indexes on the report table for the issuer recalculation | **Alternative:** recalculating from the search rows of the issuer | **Trade-off:** slightly more work per ingest; the directory stays derived from the report table as in PROJ-9 (2026-12-07)

## Implementation

- **Core:** migration `V8__withdrawal_and_deletion.sql` (`artifact_withdrawal`, `artifact_tombstone`, `withdrawn_at` on `report_entry`, `report_statement`, `profile_entry`, `profile_definition`, the two report indexes `report_issuer_time` and `report_issuer_kid_time`); `store.Withdrawals` and `store.LegalDeletion` with their SQL in `WithdrawalQueries`; `Tombstone`, `DeletionReason`, `ArtifactDeletedException`, `StoreRejectedException.Reason.ARTIFACT_DELETED`; `BlobStore.delete` (filesystem: the file; S3: every version and delete marker of the exact key with governance bypass, at most three passes, a plain delete when the store does not list versions); `IssuerDirectory.forgetReport` recalculates an issuer after its report row is erased. The search filters add `<alias>.withdrawn_at IS NULL` on the scanned rows unless `withdrawn=include`; the cursor fingerprint contains `withdrawn=include` only when it is set, so cursors of PROJ-8 stay valid.
- **Server:** `WithdrawalRoutes` (`PUT`/`DELETE /v1/artifacts/sha256/{hex}/withdrawal`), the `withdrawn` parameter and body member in `SearchRoutes`, `withdrawnAt` in the metadata, version refs and search items, `410`/`409 ARTIFACT_DELETED` through `Problems.deleted`; `cli/ArtifactCommand` (`ofc artifact delete`, `ofc artifact lift-deletion`). Four new problem codes: `INVALID_WITHDRAWN`, `WITHDRAWAL_NOT_PERMITTED`, `ARTIFACT_DELETED` (`410` on reads, `409` on writes) and `DEFINITION_WITHDRAWN`.
- **Deviations from the plan:**
  - S3 uploads now send `Content-MD5`: MinIO and S3 refuse a `PUT` into a bucket with object lock without it.
  - The early tombstone check of a blob upload runs before the bytes go to the blob store, the binding one in the store transaction. A store that passed the early check just before a deletion can leave its object in the bucket without a reference; running the deletion again removes it (runbook). The database row is never written (EC-12).
  - `ofc migrate`'s index backfill (PROJ-8) does not copy `withdrawn_at`: it only fills rows for reports stored before PROJ-8, which cannot be withdrawn.
  - PROJ-13 was merged first, so this feature adds its events to the event catalogue in `docs/operations.md` and logs them as structured events (`setMessage` with fields; the gateway `publisher` comes from the request context, not from the event).
- **Tests:** `WithdrawalAndDeletionTest` (core, embedded PostgreSQL), the blob-store contract and the versioned fake S3, `SearchQueriesExplainTest`, `ArtifactQueriesExplainTest` and `IssuerQueriesExplainTest` with a tenth withdrawn and 5,000 tombstones (AC-21), `WithdrawalRoutesTest`, `SearchRoutesTest`, `ArtifactCommandTest`, and `WithdrawalDeletionE2EIT` against the image (the deletion runs `ofc artifact delete` in the OFC container; the test bucket has object lock in governance mode).
