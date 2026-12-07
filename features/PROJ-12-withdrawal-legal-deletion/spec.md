# PROJ-12: Withdrawal and Legal Deletion

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-4 (artifact store: byte, metadata, resolution and versions endpoints; blob store)
- PROJ-5 (gateway authentication, id ownership, provenance, operator commands)
- PROJ-6 (profile and definition publication: pinned definitions are resolved at publication)
- PROJ-7 (report ingest, equivocation)
- PROJ-8 (search: the lists a withdrawal hides from)
- PROJ-9 (issuer directory, recalculated after a deletion)
- PROJ-16 (upload of evidence and other artifacts)

## User Stories
- As a publisher I want to withdraw a digest I published so that people searching the catalogue no longer find a version I no longer stand behind, while decisions pinned to it can still be reproduced.
- As a publisher I want to undo a withdrawal so that a mistake needs no operator.
- As a definition publisher I want new profiles to be refused when they pin a definition I withdrew so that nobody builds new requirements on it.
- As an evaluator or auditor I want to list withdrawn reports and profiles on request so that the catalogue never hides from me what it holds.
- As an operator I want to delete an artifact for legal reasons so that the OFC no longer serves it and keeps no trace of it except a tombstone.
- As an evaluator I want a deleted artifact to answer `410` with the deletion time and the reason category so that I can record why a pinned artifact is unavailable.
- As an operator I want to lift a deletion when its legal reason ends (e.g. a court order is lifted) so that the bytes can be published again.

## Out of Scope
- Revocation of reports (OFF extension E4, status lists): a withdrawal is not a revocation and changes no evaluation (OFF §10)
- Reasons or notes on withdrawals; free-text notes on deletions
- Withdrawal by operators; withdrawing an id with all its digests at once
- Deletion by publishers; bulk deletion
- Removing copies from backups, the PostgreSQL write-ahead log or logs already collected (combined deployment, `docs/operations.md`)
- Restoring deleted bytes from a backup or through a command: after a lift, they are published again through the normal endpoints
- The "withdrawn" chip and the `410` error pages (PROJ-15); the DCAT view
- Refusing report ingest because a record pins a withdrawn definition (PROJ-7 does not resolve definitions)

## Acceptance Criteria

**Withdrawal**
- [ ] AC-1: Given a publisher's token (PROJ-5) and `PUT /v1/artifacts/sha256/{hex}/withdrawal` for a stored digest the caller may withdraw (AC-3), then the digest is withdrawn from then on and the answer is `200` with the digest's metadata (PROJ-4 AC-21) including `withdrawnAt`; repeating the request changes nothing and returns the same `withdrawnAt`.
- [ ] AC-2: Given `DELETE /v1/artifacts/sha256/{hex}/withdrawal` by a caller who may withdraw the digest, then it is no longer withdrawn and the answer is `200` with the metadata without `withdrawnAt`; for a digest that is not withdrawn, the request changes nothing.
- [ ] AC-3: Given a `report` or `evidence` digest, then only the publisher who first stored it (its provenance `sub`, PROJ-5 AC-19) may withdraw or reinstate it; given a digest of any other type, only a publisher who owns every id the digest is held under. Anyone else gets `403` with a problem code, and nothing changes.
- [ ] AC-4: Given a digest the OFC does not hold, then `404`; a deleted digest, `410` (AC-15); a malformed digest, `400`; no gateway, an invalid or missing token, an unavailable gateway JWKS or a token without the publisher role, as in PROJ-16 AC-6. In each case nothing changes.
- [ ] AC-5: Given the bytes of a withdrawn digest are published, ingested or uploaded again, then the answer is the same as without the withdrawal (`200` for an identical re-submission, PROJ-6 AC-7, PROJ-7 AC-2, PROJ-16 AC-2; `201` when an upload adds a new id, PROJ-16 AC-2), and the digest stays withdrawn.

**Effects of a withdrawal**
- [ ] AC-6: Given a withdrawn digest, then `GET /v1/reports`, `POST /v1/reports/search` and `GET /v1/profiles` (PROJ-8) do not list it; given `withdrawn=include` (in the `POST` body `"withdrawn": "include"`), they list it like any other item, with `withdrawnAt`. Every listed item that is withdrawn has `withdrawnAt`; others have none.
- [ ] AC-7: Given `withdrawn` with a value other than `exclude` (the default) or `include`, given twice, or a cursor made with another value, then `400` with a problem code (as in PROJ-8 AC-12 and AC-15).
- [ ] AC-8: Given a withdrawn digest, then its bytes (PROJ-4 AC-10 to AC-13), its resolution by id + digest (PROJ-4 AC-18) and its metadata answer as before; the metadata and its ref in the versions list (PROJ-4 AC-23) have `withdrawnAt`.
- [ ] AC-9: Given a profile is published whose requirements pin a withdrawn definition, then the answer is `422` with the problem code `DEFINITION_WITHDRAWN` and the pointer `/requirements/<i>/statement/definition` for every such requirement, and nothing is stored; once the definition is reinstated, the same profile is accepted. An identical re-publish of a profile already stored is `200` as in AC-5.
- [ ] AC-10: Given a withdrawn report, then the issuer directory (PROJ-9) and the equivocation flag of its variants (PROJ-7 AC-13) are unchanged; given a withdrawn profile, it still works as the `profile` filter of `GET /v1/reports` (PROJ-8 AC-8).

**Legal deletion**
- [ ] AC-11: Given `ofc artifact delete --digest <hex> --reason <category>` for a stored digest, with a category of `personal-data`, `copyright`, `illegal-content`, `court-order` or `other`, then the OFC afterwards keeps only a tombstone with the digest, the artifact type, the deletion time and the category; the command prints these, logs `artifact.deleted` with them and exits `0`.
- [ ] AC-12: Given a deletion, then the bytes are gone: from PostgreSQL for reports, profiles and definitions; for the other types from the blob store: in S3 every object version of its key, also under object lock in governance mode when the command's credential may bypass it; in the filesystem store the file.
- [ ] AC-13: Given a deletion, then nothing else about the digest remains: its ids (its ref leaves the versions list, and an id + version that named it becomes free for another digest), its withdrawal, its provenance, its search index rows (PROJ-8), its part in the issuer directory (PROJ-9: `reportCount`, `firstReportAt`, `lastReportAt` and `kids` as if it had never been stored; an issuer without any report left is no longer listed) and its part in equivocation (another variant is flagged only while a differing variant remains). Only the ownership of an owned id stays, privately, also when no digest is left under it; a report id without any digest left is erased.
- [ ] AC-14: Given a missing or unknown category, a malformed digest or a digest the OFC does not hold, then the command changes nothing and exits `2` with the reason on stderr. Given a digest that is already deleted, then it completes any part left undone (AC-17), keeps the first deletion time and category, says so and exits `0`.
- [ ] AC-15: Given a deleted digest, then `GET` and `HEAD` of its byte URL, its metadata, its resolution under any id, the withdrawal endpoints and the `profile` filter of `GET /v1/reports` answer `410` with the problem code `ARTIFACT_DELETED`, `deletedAt` and `reason` (the category), never bytes.
- [ ] AC-16: Given bytes whose digest is deleted are published, ingested or uploaded, then the answer is `409` with `ARTIFACT_DELETED` and nothing is stored, whatever id or artifact type the request names.
- [ ] AC-17: Given the blob store fails during a deletion, then the tombstone is already in place (AC-15 and AC-16 hold from then on), the command exits `3` naming the digest, and running it again completes the deletion; given the database fails, nothing changes and the command exits `3`.

**Lifting a deletion**
- [ ] AC-18: Given `ofc artifact lift-deletion --digest <hex>` for a deleted digest, then the tombstone is removed, `artifact.deletion_lifted` is logged with the digest, and the command exits `0`; from then on the digest answers like any digest the OFC does not hold (`404`) until its bytes are stored again through the normal endpoints, with all their checks (an owned id stays with its owner, AC-13).
- [ ] AC-19: Given a digest that is not deleted, or a malformed digest, then `ofc artifact lift-deletion` changes nothing and exits `2` with the reason on stderr.

**Contract, performance and documentation**
- [ ] AC-20: Given `openapi.yaml`, then it describes the withdrawal endpoints, the `withdrawn` parameter, `withdrawnAt`, the `410` and `409` answers and every new problem code, and says that a withdrawal only hides from search, is not a revocation and changes no evaluation; the E2E tests validate every response against it.
- [ ] AC-21: Given at least 100,000 stored reports with 10 statements each and 1,000 profiles in embedded PostgreSQL, a tenth of them withdrawn, then the query plan of every search shape of PROJ-8 AC-20 with `withdrawn` excluded and included, the withdrawn-definition check at publication, the tombstone check at every store and read, and the issuer-directory recalculation of a deletion uses indexes and no sequential scan on the report or profile tables.
- [ ] AC-22: Given the E2E tests in the test environment, then they cover: withdrawing and reinstating a report and a profile with the search before, after and with `withdrawn=include`; another publisher's withdrawal (`403`); a profile pinning a withdrawn definition (`422`); `ofc artifact delete` of a report and of an evidence object in a MinIO bucket with versioning and object lock in governance mode (every version gone, `410` with time and category, a re-upload `409`, the issuer directory recalculated); and lifting the deletion and storing the bytes again (`201`).
- [ ] AC-23: Given `docs/operations.md`, then its legal-deletion runbook describes the categories, the credential the command needs (allowed to delete object versions and bypass governance retention, never given to `ofc serve`), what remains (the tombstone and the ownership of owned ids), that physical removal from PostgreSQL follows its vacuum and that copies in backups and collected logs disappear with the deployment's retention; and a runbook for lifting a deletion.
- [ ] AC-24: Given any response or log line of this feature, then nothing says or implies validity, trust, fitness or revocation (no "revoked", "invalid", "verified"), and no response contains a publisher `sub`.

## Edge Cases
- EC-1: Equivocating variants of a report → each variant is withdrawn on its own; the others stay listed.
- EC-2: A digest of an owned type held under two ids with different owners → only a publisher who owns both may withdraw it; anyone else gets `403`.
- EC-3: A report or evidence whose first publisher was pseudonymised (`erased:…`, PROJ-5) → nobody can withdraw it, because no token carries that `sub`; legal deletion still works.
- EC-4: An owned id is reassigned (PROJ-5) → the new owner may reinstate digests the previous owner withdrew.
- EC-5: A withdrawn digest is deleted, the deletion lifted and the bytes stored again → the digest is not withdrawn.
- EC-6: A definition pinned by stored profiles is deleted → the profiles stay unchanged and their pin answers `410`; a new profile pinning it is refused as an unresolved definition (PROJ-6 AC-4).
- EC-7: Evidence referenced by a report is deleted → the report is unchanged; the evidence `href` answers `410`.
- EC-8: A download is in progress when its digest is deleted → it may break off; every later request answers `410`.
- EC-9: The only report of an issuer is deleted → the issuer disappears from `GET /v1/issuers`.
- EC-10: The only digest under an owned id is deleted → the versions list of the id is empty (PROJ-4 AC-25); another publisher storing under the id gets `403`; the owner can store new digests under it.
- EC-11: The S3 bucket has no versioning → the one object is deleted.
- EC-12: A store and a deletion of the same digest at the same time → the digest ends up deleted; the store answers `201` (and the digest is deleted right after) or `409`.

## Technical Requirements (optional)
- The tombstone is checked in the transaction that stores a digest, so that a deleted digest can never be stored again while its tombstone stands.
- A deletion erases the database records and writes the tombstone in one transaction, then removes the bytes from the blob store; running it again is safe.
- AC-13 is the exception to PROJ-9 AC-1 ("nothing else creates, changes or removes an entry"), which PROJ-9 leaves to this feature in its Out of Scope; a withdrawal changes nothing in the directory (AC-10).
- The commands follow `docs/design-system.md` (no prompts, results on stdout, exit codes `0`, `2`, `3`, settings as `OFC_…` variables). The deletion command uses the configured blob store settings; the operator runs it with a credential that may delete object versions and bypass governance retention.
- PROJ-13 (observability) is being built in parallel: whichever of the two is merged second adds the events of this feature (`artifact.withdrawn`, `artifact.reinstated`, `artifact.deleted`, `artifact.deletion_lifted`) to the event catalogue.

## Open Questions
- [ ] _none_

## Product Decisions
- A withdrawal hides a digest from the search lists by default; `withdrawn=include` lists withdrawn items, flagged, so that evaluators and auditors can still see everything the catalogue holds. Bytes, metadata, resolution and the versions list keep working, because decisions pinned to the digest must stay reproducible (2026-12-07).
- Any artifact type can be withdrawn. Owned types by the owner of every id the digest is held under; reports and evidence, which have no owner, by the publisher who first stored the digest. Operators have no withdrawal command (2026-12-07).
- A withdrawal can be undone by the same rule, carries no reason or note (no unmoderated public text), and is not changed by re-publishing identical bytes (2026-12-07).
- Besides the search lists, a withdrawal only blocks new profiles from pinning a withdrawn definition (`422 DEFINITION_WITHDRAWN`), so that withdrawing a definition means "do not build on this". The issuer directory, equivocation and the `profile` filter are unchanged; report ingest is not affected (2026-12-07).
- A legally deleted digest answers `410 ARTIFACT_DELETED` with its deletion time and reason category (`personal-data`, `copyright`, `illegal-content`, `court-order`, `other`), so that evaluators can record why a pinned artifact is unavailable; no public note (2026-12-07).
- A deletion erases every trace except the tombstone (digest, type, time, category): ids, versions, withdrawal, provenance, index rows, its part in the issuer directory and in equivocation. Only the ownership of an owned id stays, privately, so that nobody else can take over the id (2026-12-07).
- While the tombstone stands, the same bytes are refused (`409`), so that deleted content cannot simply be uploaded again. When a legal reason ends (e.g. a court order is lifted), an operator lifts the tombstone, and the bytes can be published again through the normal endpoints with all their checks (2026-12-07).
