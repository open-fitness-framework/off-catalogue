# Design: PROJ-4 Artifact Store and Pinned Retrieval

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- store
|   +-- ArtifactStore          the one write path (store) and the read path (find, open, ids, versions)
|   +-- ArtifactType           closed list of the nine types; says which go to PostgreSQL
|   +-- Sha256 / ArtifactIds   digest and id rules (64 lowercase hex; absolute URI, at most 2048)
|   +-- BlobStore              interface: write once, open as a stream, check existence
|   +-- FileBlobStore          content-addressed directory (development, tests, single host)
|   +-- s3/S3BlobStore         S3-compatible store (production, MinIO in CI), client made on first use
+-- db/migration V2            artifact tables and their indexes

off-catalogue-server
+-- ArtifactRoutes
|   +-- GET/HEAD /artifacts/sha256/{hex}       the exact bytes
|   +-- GET /v1/artifacts/resolve?id&digest    308 to the byte URL when the pair is held
|   +-- GET /v1/artifacts/sha256/{hex}         metadata of a digest
|   +-- GET /v1/artifacts?id&limit&cursor      the versions (refs) of an id, keyset pages
+-- Problems                   RFC 9457 answers with the codes of this feature
+-- openapi.yaml               all of the above, every header and problem code
+-- ofc serve                  new options for the blob store and the public base URL

off-catalogue-e2e (against the built image in CI)
+-- seeds artifacts directly through ArtifactStore (PostgreSQL and MinIO reached on local ports)
+-- checks every response against openapi.yaml
+-- blob store contract against MinIO
+-- 4 × 256 MiB parallel download inside the 512 MB limit
+-- MinIO stopped: OFC restarted, everything but blob bytes keeps working
```

## B) Data Model

**Artifact** (one per digest, never changed after it is written):
- digest: SHA-256 of exactly the received bytes, 64 lowercase hex characters (key)
- artifact type: one of `report`, `profile`, `definition`, `method`, `schema`, `schema-bundle`, `codelist`, `configuration`, `evidence`
- media type: as given at the first store, fixed for this digest
- size in bytes
- stored at: time of the first store (UTC, microseconds)
- where the bytes are: `database` or `blob`
- the bytes themselves, only for `report`, `profile` and `definition` (at most 1 MiB)

**Artifact id** (which ids a digest is held under; evidence has none):
- id: absolute URI, at most 2048 characters, compared as an exact string (byte order, no normalisation)
- digest it points to
- stored at: copy of the artifact's time, so that the versions of an id can be paged in order from one index

Indexes: artifact by digest; id + digest (unique, also the resolution lookup); id, stored at, digest (versions with a cursor); digest, id (the sorted ids of a digest).

Stored in: PostgreSQL (metadata and the bytes of the three small types) and the configured blob store under `sha256/<hex>` for the other six types.

## C) Technical Decisions

- **Blob first, database row second.** The blob is written (write-once) before the row that makes it visible. If the database write fails, the blob is there but no endpoint can see it (AC-9); at worst an unreferenced blob is left, which `docs/operations.md` already allows.
- **Large uploads go through a temporary file.** Blob-type bytes are streamed into a temporary file while the digest is computed; only then is the digest known and the object written under `sha256/<hex>`. Memory stays small whatever the size. The three database types are read into memory, but never more than 1 MiB plus one byte, so an oversized artifact is refused early. This settles the "temporary files" open point in `docs/operations.md`: the container needs a writable temporary directory.
- **Write-once everywhere.** S3: conditional put "only if absent"; "already there" counts as success because the key is the digest. Filesystem: the bytes go to a temporary file in the store's own directory and are then hard-linked to the final name, which fails if the name exists; so a final name only ever holds complete bytes (AC-31). The database: insert-if-absent on the digest; a second caller with the same bytes waits for the first and then finds its row, so both succeed with one copy (AC-8).
- **Type and media type are checked against an existing digest before any bytes are written.** Same bytes with another type or media type are refused (AC-7); same bytes with the same type only add the id (AC-6).
- **Streaming on read.** The byte endpoint writes the stored bytes straight to the connection in 64 KiB pieces, with `Content-Length` set from the database, no compression and no range support. A client that disconnects ends the copy and aborts the S3 connection instead of reading the rest (EC-2), logged at debug only.
- **`HEAD` asks the blob store whether the object exists** (without reading it), so that it answers with the same status as `GET`, including `503` and `500`.
- **`304` needs only the database.** The ETag is the digest, so a matching `If-None-Match` is answered without touching the blob store.
- **The S3 client is made on first use, with time limits** (2 s to connect, 10 s per read). The OFC therefore starts and serves everything else while MinIO is down (AC-29). Unreachable, slow, wrong credentials or a missing bucket all become "blob store unavailable" (`503`, `Retry-After`, event `blob_store.unavailable`); credential and bucket problems are logged at error level with the S3 error code, never a credential (EC-5). A missing object is `500` with `artifact.bytes_missing` (AC-17).
- **Problem codes:** `INVALID_DIGEST`, `INVALID_ARTIFACT_ID`, `MISSING_PARAMETER`, `INVALID_LIMIT`, `INVALID_CURSOR`, `ARTIFACT_NOT_FOUND`, `BLOB_STORE_UNAVAILABLE`, `ARTIFACT_BYTES_MISSING`, `INTERNAL_ERROR`. A parameter given twice is `400` with the code of that parameter, because it is ambiguous.
- **Opaque cursor** = the last ref's time and digest plus a short fingerprint of the id, encoded as base64url. A cursor from another id or one that does not decode is `400`. `next` is the full URL of the next page, the same as in the `Link` header.
- **Absolute URLs** for `Location`, `href` and `next` when `OFC_PUBLIC_BASE_URL` is set, otherwise root-relative paths.
- **Id rule** (no `java.net` in the core): a scheme, a colon and at least one more character, all from the RFC 3986 character set (non-ASCII has to be percent-encoded), at most 2048 characters. Ids are ASCII, so every id fits into an index entry.
- **`EXPLAIN` tests** run the exact SQL of every new lookup on embedded PostgreSQL with 100,000 artifacts and fail on any sequential scan of the artifact tables (AC-27).
- **E2E seeding** uses the same `ArtifactStore` the publishing features will use, connected to the test environment's PostgreSQL and MinIO on local ports (added to `deploy/compose.test.yml`). The memory and MinIO-down tests control the containers with the `docker` command of the CI runner (found by their compose service label); they are skipped only when no test environment is around (`SERVICES` not set), never in CI.

## D) Dependencies

- `off-catalogue-core`: JDBI 3 core (database access, as `docs/stack.md` says); AWS SDK for Java v2 `s3` with the `url-connection-client` HTTP client (no Netty, no Apache client); test: ArchUnit (the core uses no HTTP framework, `java.net` and the AWS SDK only in `store.s3`)
- `off-catalogue-e2e`: `off-catalogue-core` and its test classes (seeding, blob store contract), PostgreSQL driver, Jackson YAML is not needed (the document is read from `/openapi.json`)
- off-core is not added yet: this feature needs only the digest format (`sha-256`, lowercase hex), not its validation; it comes with PROJ-6/PROJ-7.

## E) Backend Needed?

Yes: storage in PostgreSQL and the blob store, and the four read endpoints. There is no public write path (Product Decisions).

## F) Operations

- **New dependencies → health check:** the blob store (`storage`, critical) is already listed in `health.components`; its readiness check is PROJ-3. No change to `/readyz` here.
- **New state → `state`:** none new. Tables in the existing database `db` and objects in the already documented bucket `ofc-artifacts` (or volume `ofc-blobs`). `state` stays `[]` (see the deviation in `docs/operations.md`).
- **New secrets (names only):** none. `OFC_S3_SECRET_ACCESS_KEY_FILE` is already listed and is now read; the file is read at start, its content never logged.
- **Configuration read from now on:** `OFC_BLOB_STORE` (`s3` or `file`, required by `ofc serve`), `OFC_S3_ENDPOINT`, `OFC_S3_REGION`, `OFC_S3_BUCKET`, `OFC_S3_ACCESS_KEY_ID`, `OFC_S3_PATH_STYLE`, `OFC_BLOB_DIR`, `OFC_PUBLIC_BASE_URL`.
- **Pipeline:** `deploy/compose.test.yml` publishes PostgreSQL (`5432`) and MinIO (`9000`) on the runner, so that the E2E tests can seed the store directly. Nothing else changes.
- **Feature flag:** none (read-only endpoints, no write path).

## Decision Log

- **Decision:** temporary file while hashing blob-type uploads | **Alternative:** S3 multipart upload to a staging key and copy | **Trade-off:** needs local disk the size of the largest artifact; in return the same code path for S3 and the filesystem, no staging objects left in the bucket (2026-12-06)
- **Decision:** hard link to the final name in the filesystem store | **Alternative:** atomic rename | **Trade-off:** needs a filesystem with hard links (all common Linux ones); a rename would silently replace an existing file, which is not write-once (2026-12-06)
- **Decision:** copy the artifact's time into the id table | **Alternative:** join the artifact table for the order | **Trade-off:** a few bytes per id; the versions page is read from one index without sorting (2026-12-06)
- **Decision:** own digest and id types in the core | **Alternative:** off-core's `Digest` and `ArtifactRef` | **Trade-off:** a little duplication now; avoids pulling off-core's JSON and schema libraries into a feature that does not validate content (2026-12-06)
- **Decision:** separate top-level problem codes per parameter | **Alternative:** one `INVALID_REQUEST` with a `violations` list | **Trade-off:** `violations` with JSON Pointers fit request bodies, not query parameters; one code per cause is easier to test and to document (2026-12-06)

## Implementation

- **Core** (`…catalogue.store`): `ArtifactStore` (the one write path and all lookups, SQL in `ArtifactQueries`), `ArtifactType`, `Sha256`, `ArtifactIds`, `MediaTypes`, the opaque `VersionsCursor`, `BlobStore` with `FileBlobStore` and `s3.S3BlobStore`. Migration `V2__artifact_store.sql` with the tables `artifact` and `artifact_id`, check constraints for the type list, the 1 MiB limit and "bytes in the row exactly for the three database types". JDBI is used for database access.
- **Server**: `ArtifactRoutes` (the four endpoints), `ProblemCode`/`Problems`/`ProblemException` (RFC 9457), `QueryParameters` (RFC 3986 decoding, `+` stays a plus sign), `PublicUrls`. Compression is switched off for the whole server. Unexpected errors answer `500 INTERNAL_ERROR` without details; the log names only the exception class. `ofc serve` reads the blob store options (exit code 2 if they are incomplete) and `OFC_PUBLIC_BASE_URL`.
- **Tests**: blob store contract (`BlobStoreContract`) against the filesystem store and against a small fake S3 server in every build, against MinIO in the E2E tests. `EXPLAIN` tests on 100,000 artifacts (`ArtifactQueriesExplainTest`). ArchUnit: no HTTP, jte or picocli in the core; `java.net` and the AWS SDK only in `store.s3`. Every server and E2E response is checked against `openapi.yaml` by `OpenApiContract` (server test-jar). The E2E tests seed through `ArtifactStore`; `ContainersE2EIT` (AC-28, AC-29) runs last and only when the pipeline's compose environment is there (`SERVICES` set).
- **Deviations from the plan:**
  - The AWS SDK classes reference Error Prone annotations; `error_prone_annotations` is a `provided` dependency of the core so that `-Werror` stays on.
  - The S3 client retries a request once (two attempts) so that a stopped MinIO answers quickly with `503`.
  - The bytes of a `HEAD` request are checked with an S3 `HEAD`; when the answer is `404`, a bucket check tells a missing object (`500`) from a missing bucket (`503`).
  - `Retry-After` is 10 seconds.
- **Verified locally**: `./mvnw -B verify` green. The E2E suite (except the two container tests) ran green against the shaded JAR with embedded PostgreSQL and the fake S3; a single 256 MiB download through the S3 path was byte-identical with a peak RSS of about 200 MB at a 300 MB heap. The four parallel downloads and the MinIO-down test need the CI test environment (no Docker daemon in the factory).
