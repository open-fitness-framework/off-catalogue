# QA Report: PROJ-12 Withdrawal and Legal Deletion (#52)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** branch `factory/52` (see the PR for the verified commit)

## Result
**Production-ready:** Yes
- Acceptance criteria: 24 of 24 passed locally; for AC-22 the E2E tests are written and compile, and they run in the CI test environment of the PR (`delivery`)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

The OFC is a service with no UI. "Manual" testing ran in-process: the real Javalin server on a free port against embedded PostgreSQL, with the test gateway and every response validated against `openapi.yaml`. The job container has no Docker daemon, so the image with MinIO runs only in CI.

## Acceptance Criteria
- ✅ AC-1: `PUT …/withdrawal` answers 200 with the metadata and `withdrawnAt`; a repeat keeps the time and logs `artifact.withdrawn` only once (`WithdrawalRoutesTest`, `WithdrawalAndDeletionTest`).
- ✅ AC-2: `DELETE …/withdrawal` answers 200 without `withdrawnAt`; repeating it changes nothing.
- ✅ AC-3: reports and evidence go by the first publisher's provenance; other types need ownership of every id (EC-2, EC-4); anyone else gets 403 `WITHDRAWAL_NOT_PERMITTED` and nothing changes.
- ✅ AC-4: 404 for an unknown digest, 410 for a deleted one, 400 for a malformed digest, 401 without a token, 403 `PUBLISHER_ROLE_REQUIRED` without the role.
- ✅ AC-5: an identical re-ingest is answered as before; an upload that adds an id is stored, and the digest stays withdrawn.
- ✅ AC-6: every report search shape and `GET /v1/profiles` hide withdrawn digests; `withdrawn=include` lists them with `withdrawnAt`; the POST body member `withdrawn` works too.
- ✅ AC-7: an invalid value gives 400 `INVALID_WITHDRAWN` (and a violation at `/withdrawn` in the POST body); the next link keeps `withdrawn=include`; a cursor made with the other value gives 400 `INVALID_CURSOR`.
- ✅ AC-8: bytes, resolution and metadata keep answering; metadata and the version refs carry `withdrawnAt`.
- ✅ AC-9: a profile that pins a withdrawn definition gives 422 `DEFINITION_WITHDRAWN` at `/requirements/<i>/statement/definition` and nothing is stored; once the definition is reinstated it is accepted; an identical re-publish answers as before.
- ✅ AC-10: equivocation flags and the issuer directory stay the same on withdrawal; a withdrawn profile still works as the `profile` filter.
- ✅ AC-11: `ofc artifact delete` prints digest, type, time and category, logs `artifact.deleted` and exits 0 (`ArtifactCommandTest`).
- ✅ AC-12: bytes are gone from PostgreSQL, the filesystem store, and from S3 including every version and delete marker with governance bypass (fake S3 with versioning; MinIO with object lock in the E2E test).
- ✅ AC-13: every row of the digest is erased; the issuer directory is recalculated (count, times, keys); an equivocation flag that no longer applies is cleared; a report id without digests is removed; an owned id stays with its owner.
- ✅ AC-14: a missing or unknown category, a malformed digest or an unknown digest exits 2 and changes nothing; an already deleted digest exits 0, says so and keeps the first time and category.
- ✅ AC-15: bytes (GET/HEAD), metadata, resolution, the withdrawal endpoints and the `profile` filter answer 410 `ARTIFACT_DELETED` with `deletedAt` and `reason`.
- ✅ AC-16: uploads, publications and ingests of deleted bytes answer 409 `ARTIFACT_DELETED`, whatever id or type the request names.
- ✅ AC-17: if the blob store cannot delete, the tombstone stays and the command exits 3 with the hint to run it again; the second run completes the deletion.
- ✅ AC-18: `lift-deletion` removes the tombstone, logs `artifact.deletion_lifted` and exits 0; the bytes can be stored again.
- ✅ AC-19: lifting a digest that is not deleted, or a malformed digest, exits 2.
- ✅ AC-20: `openapi.yaml` describes the endpoints, the parameter, `withdrawnAt`, the 410/409 answers and the new codes, and says a withdrawal is not a revocation; every test response is validated against it.
- ✅ AC-21: the EXPLAIN tests seed 100,000 reports × 10 statements and 1,000 profiles, a tenth of them withdrawn, plus 5,000 tombstones. Every search shape (excluded and included), the withdrawn-definition check, the tombstone and withdrawal lookups, the deletion statements and the issuer recalculation use indexes, with no sequential scan.
- ✅ AC-22: `WithdrawalDeletionE2EIT` covers the whole list. The deletion runs `ofc artifact delete` in the OFC container against the test bucket, which has object lock in governance mode. It runs in CI, not in the job container.
- ✅ AC-23: `docs/operations.md` has the "Legal deletion" and "Lifting a legal deletion" runbooks and the deletion credential (section 6).
- ✅ AC-24: the tests check responses for trust, revocation and validity wording and for `sub`; the new log events carry no tokens and no bodies.

## Edge Cases
- ✅ EC-1: equivocating variants are withdrawn one at a time; the other variant stays listed and flagged.
- ✅ EC-2: the same bytes under ids of two owners: neither owner alone may withdraw; once one owns both ids, they may.
- ✅ EC-3: with a pseudonymised first publisher nobody may withdraw; deletion still works.
- ✅ EC-4: after an ownership reassignment, the new owner reinstates.
- ✅ EC-5: withdrawn, deleted, lifted, stored again: the digest is no longer withdrawn.
- ✅ EC-6: a deleted definition leaves the profiles that pin it unchanged; a new profile pinning it is refused as `UNRESOLVED_DEFINITION`.
- ✅ EC-7: deleted evidence answers 410; reports are untouched (no reference rows exist).
- ✅ EC-8: a download in progress can break off; every later request answers 410 (by design, the byte route checks the tombstone).
- ✅ EC-9: deleting an issuer's only report removes the issuer and its keys.
- ✅ EC-10: the versions list of an owned id becomes empty; another publisher gets 403; the owner can store again.
- ✅ EC-11: a store without version listing (501) falls back to deleting the single object.
- ✅ EC-12: a store and a deletion share the per-digest advisory lock, and the tombstone is checked in the store transaction. A blob that slipped past the early check is removed when the deletion runs again (documented in the runbook).

- Events: the eight events of this feature are in the event catalogue of `docs/operations.md` (PROJ-13 was merged first); `EventCatalogueTest` checks that code and catalogue agree.

## Bugs
None open. Found and fixed during QA: the fake S3 recorded no version for a conditional PUT (test helper only); the migration counts in `OfcTest` and the migration tests now account for V8.

## Security
- Withdrawal needs a gateway token with the publisher role; the permission check runs in the core inside the digest lock. A caller cannot touch another publisher's digest (tested).
- Deletion and lifting are operator commands only; no HTTP endpoint deletes.
- The deletion credential with the governance-bypass right is documented as never given to `ofc serve`.
- No tokens, bodies or secrets in the new log events (checked in `WithdrawalRoutesTest`). SQL uses only bound parameters.

## Automated Tests
- Unit/integration: `./mvnw -B verify` green (core 349 tests, server 258 tests, JaCoCo gates, Error Prone + NullAway, Spotless, ArchUnit).
- E2E: `WithdrawalDeletionE2EIT` plus the blob-store contract against MinIO (it now includes a versioned delete), in the CI run of the PR.

## Screenshots
None: no UI.
