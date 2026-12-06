# Design: PROJ-16 Upload of Evidence and Other Artifacts

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- store/ArtifactStore          unchanged write path: early ownership and type-lock check before
                                 any byte is read, temporary file while hashing, blob first, row second

off-catalogue-server
+-- UploadRoutes                 POST /v1/artifacts: the order of checks, the response, the logs
+-- upload
|   +-- UploadSettings           size limit and media-type allowlist per type, concurrency, idle time
|   +-- ContentDigestHeader      strict parser of the Content-Digest header (structured dictionary)
|   +-- LimitedUpload            the request body as a stream: counts bytes, stops at the limit,
|                                tells "client broke off" apart from "our disk failed"
+-- ArtifactRoutes               the metadata JSON is shared with the upload answer
+-- CatalogueServer              explicit 30-second idle time for every read and write
+-- cli/UploadOptions            OFC_UPLOAD_MAX_BYTES_<TYPE>, OFC_UPLOAD_MEDIA_TYPES_<TYPE>,
                                 OFC_UPLOAD_CONCURRENCY; invalid → exit code 2
+-- openapi.yaml                 POST /v1/artifacts with every header, limit and problem code

off-catalogue-e2e
+-- UploadE2EIT                  every case of AC-20 against the built image with the PROJ-5 gateway
+-- ContainersE2EIT              four parallel 64 MiB schema bundles inside the 512 MB limit (AC-19)
```

## B) Data Model

Nothing new. Uploads end up in the existing artifact, id, held-id and provenance tables of PROJ-4 and PROJ-5, and in the blob store under `sha256/<hex>`.

In memory only: the upload settings (read at start) and a counter of uploads in progress.

On disk, for the duration of one upload: one temporary file in the JVM's temporary directory, deleted when the upload ends, whatever the outcome. Worst case: concurrency × the largest size limit (4 × 64 MiB = 256 MiB by default).

## C) Technical Decisions

- **Every check that does not need the bytes runs before the body is read**, in this order:
  1. gateway token (`503 GATEWAY_NOT_CONFIGURED`, `401 AUTHENTICATION_FAILED`, `503 GATEWAY_JWKS_UNAVAILABLE`), then the publisher role (`403 PUBLISHER_ROLE_REQUIRED`). Callers without a valid token learn nothing about parameters or limits.
  2. query parameters: `artifactType` (`400 MISSING_PARAMETER` / `400 INVALID_ARTIFACT_TYPE`, `422 ARTIFACT_TYPE_NOT_ACCEPTED` for `report`, `profile`, `definition`), `id` (`400 MISSING_PARAMETER`, `400 INVALID_ARTIFACT_ID`, `400 ID_NOT_ALLOWED` for evidence).
  3. `Content-Encoding` other than `identity` (`415 UNSUPPORTED_CONTENT_ENCODING`).
  4. `Content-Type`: missing, malformed or off the list of the type (`415 UNSUPPORTED_MEDIA_TYPE`); active content (`415 ACTIVE_CONTENT_NOT_ACCEPTED`).
  5. `Content-Length` over the limit of the type (`413 UPLOAD_TOO_LARGE`).
  6. `Content-Digest` (`400 INVALID_CONTENT_DIGEST`).
  7. a free upload slot (`503 TOO_MANY_UPLOADS` with `Retry-After`).
  8. the store's own early check of the id: type lock (`409 CONFLICTING_ID_TYPE`), owner (`403 ID_OWNED_BY_ANOTHER_PUBLISHER`, `403 ID_WITHOUT_OWNER`).
  
  Only then is the body read. Jetty sends `100 Continue` only when the body is first read, so a client using `Expect: 100-continue` gets every refusal above before it sends a byte (EC-2).
- **After the bytes:** a digest mismatch is `422 DIGEST_MISMATCH`; the same bytes held with another type or media type is `409 CONFLICTING_DIGEST`; the store then checks ownership again inside its transaction (EC-3).
- **The body is streamed from the connection into the store**, which writes it into a temporary file while it computes the digest (PROJ-4). A counting stream around the request body stops with `413` as soon as one byte more than the limit has arrived, also without `Content-Length`. Memory use does not depend on the upload size.
- **Broken uploads:** the counting stream marks every read error of the request body (client gone, fewer bytes than `Content-Length`, nothing received for 30 seconds) as "aborted". The store deletes its temporary file in every case; the route logs `artifact.upload_aborted` at info level and tries to answer `400 UPLOAD_INCOMPLETE` (usually nobody is listening any more). Any other I/O error during the store is a problem of the temporary directory (full, not writable): `503 TEMPORARY_STORAGE_UNAVAILABLE` with `Retry-After`, logged at error level (EC-10).
- **30 seconds without bytes:** the server's idle time is set explicitly to 30 seconds for every read and write of a request (it was Jetty's default already), so a stalled upload ends with a read error after 30 seconds.
- **Concurrency:** a counter with `OFC_UPLOAD_CONCURRENCY` slots (default 4). A request that finds no free slot is answered at once with `503 TOO_MANY_UPLOADS` and `Retry-After`; the slot is given back when the upload ends, whatever the outcome.
- **Blob store unavailable:** the store writes the blob before the row, so nothing becomes visible; `503 BLOB_STORE_UNAVAILABLE` with `Retry-After` (existing code).
- **`Content-Digest`:** parsed as an RFC 8941 dictionary (RFC 9530), several header lines joined with a comma. Only the `sha-256` member counts; it has to be a byte sequence of 32 bytes, otherwise the header is `400`. Members of other algorithms are ignored (EC-9).
- **Media types:** the `type/subtype` of `Content-Type` is compared case-insensitively with the list; parameters are allowed and the whole value is stored exactly as sent. A value the store would not accept (over 255 characters, broken parameters) is `415` as well. `multipart/form-data` is on no list (EC-7).
- **Settings** (`ofc serve` options with their `OFC_…` variables, like the existing ones): `OFC_UPLOAD_MAX_BYTES_EVIDENCE` (16 MiB), `…_SCHEMA_BUNDLE` (64 MiB), `…_CODELIST` (16 MiB), `…_METHOD` (4 MiB), `…_SCHEMA` (4 MiB), `…_CONFIGURATION` (1 MiB), in bytes; `OFC_UPLOAD_MEDIA_TYPES_<TYPE>` comma-separated `type/subtype` entries; `OFC_UPLOAD_CONCURRENCY` (4). Not a positive whole number, an empty list, an entry that is not `type/subtype` (also one with parameters, EC-11), an active-content entry, or a concurrency below 1 → exit code `2` with the name of the setting.
- **Answer:** `201` when something new was recorded (new digest or new id for a known digest), `200` when nothing changed; both with `Location: /v1/artifacts/sha256/<hex>` (absolute with `OFC_PUBLIC_BASE_URL`) and the same metadata JSON as `GET /v1/artifacts/sha256/<hex>`, with `Cache-Control: no-store`.
- **Logs:** `artifact.uploaded` with `publisher`, `digest`, `artifactType`, `size` and `outcome` (`stored`, `id_added`, `unchanged`); `artifact.upload_rejected` with `publisher` (once the token is checked) and `code`; `artifact.upload_aborted` with `publisher` and the bytes received so far (a count). Never bytes, tokens, the query string or the id.
- **Problem codes:** one per cause, all listed in `openapi.yaml`: new `PUBLISHER_ROLE_REQUIRED`, `ID_OWNED_BY_ANOTHER_PUBLISHER`, `ID_WITHOUT_OWNER` (403), `CONFLICTING_ID_TYPE`, `CONFLICTING_DIGEST` (409), `INVALID_ARTIFACT_TYPE`, `ID_NOT_ALLOWED`, `INVALID_CONTENT_DIGEST`, `UPLOAD_INCOMPLETE` (400), `ARTIFACT_TYPE_NOT_ACCEPTED`, `DIGEST_MISMATCH` (422), `UPLOAD_TOO_LARGE` (413), `UNSUPPORTED_MEDIA_TYPE`, `ACTIVE_CONTENT_NOT_ACCEPTED`, `UNSUPPORTED_CONTENT_ENCODING` (415), `TOO_MANY_UPLOADS`, `TEMPORARY_STORAGE_UNAVAILABLE` (503, retryable).

## D) Dependencies

None new. The structured-field parser for `Content-Digest` is about 200 lines of own code (no library for RFC 8941 in the stack).

## E) Backend Needed?

Yes: the write endpoint itself, with the gateway check, the store and the blob store.

## F) Operations

- **New dependencies → health check:** none (blob store and gateway JWKS are already listed).
- **New state → `state`:** none. Temporary upload files are already listed in `docs/operations.md` (no backup).
- **New secrets (names only):** none.
- **Configuration:** the upload settings above replace the proposed "upload limits" line in `docs/operations.md`, with the worst-case temporary space (256 MiB by default) and the note that the temporary directory must not be a `tmpfs` inside the 512 MB memory limit (disk, or a `tmpfs` sized for it on top of the 512 MB).
- **Pipeline:** none. The test environment's OFC writes temporary files to the container's own disk (`/tmp`, not a `tmpfs`), so the 512 MB limit holds with the default settings.
- **Feature flag:** none (the gateway settings switch the write layer on, PROJ-5).

## Decision Log

- **Decision:** token and role before parameter checks | **Alternative:** parameters first | **Trade-off:** a caller without a valid token learns nothing about the endpoint's rules; a publisher with a broken request pays one token check (2026-12-06)
- **Decision:** concurrency slot taken after all header checks | **Alternative:** slot first | **Trade-off:** invalid requests never block a valid upload; the slot check costs nothing either way (2026-12-06)
- **Decision:** size limit enforced by a counting stream in the server | **Alternative:** a size limit parameter of `ArtifactStore.store` | **Trade-off:** the limits stay part of the upload endpoint's configuration; the core keeps one write path for every future caller (2026-12-06)
- **Decision:** one idle time of 30 seconds for the whole server | **Alternative:** a separate timer per upload | **Trade-off:** downloads to a client that reads nothing for 30 seconds are also cut (as before with Jetty's default); no extra timer thread per upload (2026-12-06)
- **Decision:** separate `403` codes for "another publisher" and "no owner yet" | **Alternative:** one ownership code | **Trade-off:** one more code to document; the publisher knows whether to ask an operator (2026-12-06)

## Implementation

- **Server:** `UploadRoutes` (`POST /v1/artifacts`), package `server.upload` with `UploadSettings`, `ContentDigestHeader` (strict RFC 8941 dictionary parser), `LimitedUpload` and its two exceptions (`UploadTooLargeException`, `UploadAbortedException`); `cli/UploadOptions` (the `ofc serve` options). `ArtifactRoutes` shares its metadata JSON (`metadataBody`). The core is unchanged: the store's early id check and its temporary-file write path already did what the design needs.
- **Problem codes:** as planned, 17 new codes in `ProblemCode` and `openapi.yaml`.
- **Deviations from the plan:**
  - Jetty hands out its own spelling of well-known header values (e.g. `application/json; charset=utf-8` for `application/JSON; charset=utf-8`), because its header cache compares values case-insensitively. `CatalogueServer` now sets the cache to case-sensitive, so that the `Content-Type` is stored exactly as sent (AC-1). Jetty still writes its own spelling when the byte endpoint of PROJ-4 *serves* that media type (`Content-Type` of `GET /artifacts/sha256/<hex>`); the stored value and the metadata are exact. Left as is: the spec of this feature asks for the stored value, and the servlet response offers no way around it.
  - `OFC_UPLOAD_CONCURRENCY` also has an upper bound (1024), so that a typo cannot turn the limit off.
  - The memory test of AC-19 runs in `ContainersE2EIT` (it needs the container's state); the parallel uploads themselves are a helper of `UploadE2EIT`.
- **Verified locally:** `./mvnw -B verify` green with the coverage gates. The E2E suite (35 tests; the three container tests need the CI test environment) ran green against the runnable JAR with embedded PostgreSQL, the fake S3 of the core tests and the test gateway, the JAR started with `-Xmx160m`: four parallel 64 MiB schema bundles were stored and downloaded byte-identical, peak RSS about 200 MB, no temporary file left in `/tmp`. The S3 path streams the temporary file to the blob store (checked against a JAR at `-Xmx160m`; nothing buffers the whole object).
