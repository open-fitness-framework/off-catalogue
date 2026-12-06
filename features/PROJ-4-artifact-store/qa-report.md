# QA Report: PROJ-4 Artifact Store and Pinned Retrieval (#15)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `aed11f2` · CI run of PR #16

## Result
**Production-ready:** Yes
- Acceptance criteria: 32 of 32 passed · edge cases: 7 of 7 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## How it was tested
- `./mvnw -B verify` (enforcer, Spotless, Error Prone + NullAway, all unit and integration tests on embedded PostgreSQL 19, JaCoCo gates): green. Core 115 tests, server 57 tests.
- E2E suite (`off-catalogue-e2e`) run locally against the shaded `ofc.jar` with embedded PostgreSQL and a fake S3 server: 18 tests green, the two container tests skipped (no Docker daemon in the factory).
- E2E suite in the CI test environment of PR #16 (built image, PostgreSQL 19, MinIO, 512 MB limit), including the container tests: see "Automated Tests".
- Platform checks: `actionlint`, `hadolint`, `docker compose config` for `deploy/compose.test.yml`, `delivery.json` schema: green.

## Acceptance Criteria
- ✅ AC-1: digest over exactly the received bytes; report/profile/definition in PostgreSQL, the six other types in the blob store under `sha256/<hex>` (`ArtifactStoreIntegrationTest`, `FileBlobStoreTest.keepsObjectsUnderTheirDigest`, `S3BlobStoreTest.writesUnderTheDigestKey`).
- ✅ AC-2: unknown types (`credential`, `Report`) refused, nothing stored.
- ✅ AC-3: expected-digest mismatch refused, nothing stored; matching digest accepted.
- ✅ AC-4: 1 MiB + 1 byte refused for all three database types, exactly 1 MiB accepted; blob types may be larger.
- ✅ AC-5: missing id, non-absolute URI and ids over 2048 characters refused; evidence with an id refused.
- ✅ AC-6: same bytes under a new id only add the id (blob not rewritten, checked by its modification time); same id again changes nothing.
- ✅ AC-7: same bytes with another type or media type refused, the stored artifact and its ids unchanged.
- ✅ AC-8: 8 concurrent stores of two artifacts: one row and one blob each, all calls succeed.
- ✅ AC-9: database write failure injected by a trigger: the blob exists, the artifact is visible through no lookup.
- ✅ AC-10: `200`, exact bytes, all headers with the exact values, no `Content-Encoding` even with `Accept-Encoding: gzip, br`; 5 MiB blob byte-identical.
- ✅ AC-11: `HEAD` has the same status and headers as `GET`, no body (also for `404`, `500`, `503`).
- ✅ AC-12: `304` without body for the ETag, its weak form, a list containing it and `*`; `200` for another ETag.
- ✅ AC-13: `Range: bytes=0-3` ignored, full body, no `Content-Range`.
- ✅ AC-14: unknown digest `404 ARTIFACT_NOT_FOUND`.
- ✅ AC-15: uppercase and short digests `400 INVALID_DIGEST`.
- ✅ AC-16: blob store unavailable → `503 BLOB_STORE_UNAVAILABLE` with `Retry-After: 10`, `blob_store.unavailable` logged; S3 timeouts, refused connections, `5xx`, wrong credentials and a missing bucket all classified as unavailable (`S3BlobStoreTest`, `ArtifactRoutesTest`, E2E `ContainersE2EIT`).
- ✅ AC-17: object missing → `500 ARTIFACT_BYTES_MISSING`, `artifact.bytes_missing digest=…` at error level (server test and E2E against MinIO).
- ✅ AC-18: `308` with `Location` and immutable `Cache-Control`; absolute with `OFC_PUBLIC_BASE_URL`, root-relative without.
- ✅ AC-19: digest under another id, id with other digests, evidence and unknown pairs: `404`.
- ✅ AC-20: missing, invalid, overlong, repeated `id`; missing, uppercase or prefixed `digest`: `400` with `MISSING_PARAMETER`, `INVALID_ARTIFACT_ID` or `INVALID_DIGEST`.
- ✅ AC-21: all fields with the exact values, ids sorted, empty for evidence.
- ✅ AC-22: `404` and `400` with problem codes.
- ✅ AC-23: refs with all fields, oldest first, equal times ordered by digest.
- ✅ AC-24: pages of 2 over 5 refs: `next` and `Link` equal, no ref repeated or skipped, the last page has neither.
- ✅ AC-25: unknown id → empty list; invalid limits (`0`, `1001`, `-1`, `abc`, `1.5`), malformed, empty and foreign cursors → `400`.
- ✅ AC-26: every endpoint, response, header and problem code in `openapi.yaml` (valid OpenAPI 3.1; a test checks that every `ProblemCode` is documented); every response in the server tests and the E2E tests is validated against the document (`OpenApiContract`).
- ✅ AC-27: `EXPLAIN` on 100,000 artifacts: by digest, id + digest, ids of a digest and the versions (first page and with cursor) use indexes, no sequential scan and no sort.
- ✅ AC-28: in the CI test environment (OFC container with a 512 MB limit, checked by the test), a 256 MiB evidence object seeded into MinIO was downloaded four times at once; all four byte-identical (size and SHA-256); afterwards the container was the same running container (`Running` true, `OOMKilled` false, restart count 0, same start time).
- ✅ AC-29: in the CI test environment, MinIO stopped and the OFC container restarted: `/livez` `200` and still running after 5 s; report, profile and definition bytes, metadata, resolution and the versions list served; method and evidence bytes `503` with `Retry-After`; `blob_store.unavailable` in the container log without the S3 password.
- ✅ AC-30: `BlobStoreContract` (write-once, streamed read, missing object, early close, concurrent puts, empty object) against `FileBlobStore` and a fake S3 server in every build, against MinIO in the E2E tests (`MinioBlobStoreContractE2EIT`).
- ✅ AC-31: an interrupted write leaves no file under `sha256/<hex>` and no staging file.
- ✅ AC-32: `artifact.stored` once per new digest with digest, type, size and location (`database`, `file`, `s3`); no bytes in any log line; S3 settings never print the secret, S3 errors keep only code and status.

## Edge Cases
- ✅ EC-1: empty artifact stored and served with `Content-Length: 0`, digest `e3b0c442…`.
- ✅ EC-2: a client that disconnects after 1 KiB of 8 MiB: the blob stream is closed, nothing logged at info or above, the server keeps serving. For S3, closing before the end aborts the connection instead of reading the rest.
- ✅ EC-3: ids with `?`, `&`, `+` and `#` percent-encoded are compared exactly; `+` stays a plus sign; a different decoded value is a different id.
- ✅ EC-4: bytes stored as report, then as evidence: refused, the report unchanged.
- ✅ EC-5: wrong credentials (`AccessDenied`) and a missing bucket → `503`, logged at error level with the S3 error code, never the secret.
- ✅ EC-6: `HEAD` for an unknown digest → `404` without body.
- ✅ EC-7: 101 ids → the first 100 in sort order, `idsTruncated: true`.

## Bugs
- None open. Found and fixed during the build: a `HEAD` for a blob whose bucket is missing would have answered `500` instead of `503`, because an S3 `HEAD` error has no body; `exists` now checks the bucket when the object is missing.

## Security
- No findings.
- SQL: every query is parameterised; ids and digests never reach SQL text.
- Path traversal: blob paths and keys are built only from validated 64-hex digests.
- Header injection: media types are syntax-checked at store time (no control characters); `Location`, `href`, `Link` and `next` contain only digests and fully percent-encoded ids.
- Stored HTML/SVG: served with `Content-Security-Policy: sandbox; default-src 'none'` and `nosniff`.
- Logs and errors: no artifact bytes, no query strings, no credentials; unexpected errors answer `INTERNAL_ERROR` without details (tested with a closed database pool: no JDBC URL, host or pool name in the body).
- Secrets: the S3 secret is read from `OFC_S3_SECRET_ACCESS_KEY_FILE`; no key material in the repository (gitleaks clean); test credentials are the existing recognisable test values of `deploy/compose.test.yml`.
- Resource use: page size at most 1000, ids at most 2048 characters, database types read at most 1 MiB + 1 byte into memory, blob bytes streamed in 64 KiB pieces.

## Automated Tests
- Unit/integration: `ValuesTest`, `FileBlobStoreTest`, `S3BlobStoreTest` (fake S3), `ArtifactStoreIntegrationTest`, `ArtifactQueriesExplainTest`, `ArchitectureTest`, `ArtifactRoutesTest`, `QueryParametersTest`, `OpenApiDocumentTest`, `OfcTest`.
- E2E: `ArtifactsE2EIT`, `MinioBlobStoreContractE2EIT`, `ContainersE2EIT` (AC-28, AC-29), `OperationsE2EIT`.
- CI run of PR #16 ([job](https://github.com/open-fitness-framework/off-catalogue/actions/runs/47657161597/job/146106198672)): `Java 21` and `Java 25` green; image built and scanned; E2E in the test environment 20 tests, 0 failures, 0 skipped (`OperationsE2EIT` 2, `MinioBlobStoreContractE2EIT` 6, `ArtifactsE2EIT` 10, `ContainersE2EIT` 2).
- First CI run found a pipeline interaction, fixed in `aed11f2`: Failsafe ignored `-DskipTests`, so the pipeline's `install` step already ran the E2E tests including the MinIO stop, and the real E2E run then met a MinIO without its bucket. The E2E execution now honours `skipTests`, and the outage test restarts MinIO and recreates the bucket in a `finally` block.

## Screenshots
- None: this feature has no pages (API only).
