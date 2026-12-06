# PROJ-4: Artifact Store and Pinned Retrieval

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-2 (CI and test environment: database, migrations, the test environment with PostgreSQL and MinIO)

## User Stories
- As an evaluator or agent (e.g. the OVA request builder) I want to get the exact bytes for an `ArtifactRef` (id + digest) so that I can build requests from pinned inputs only.
- As a consumer who has only a digest I want to download the bytes and learn what they are (type, media type, size, ids) so that I can use them correctly.
- As a consumer who has only an id I want to see which digests (versions) the catalogue holds for it so that I can pick one to pin.
- As a later publishing feature (PROJ-5 to PROJ-7) I want one write-once store for every artifact type so that every publication path stores bytes the same way.
- As the combined deployment I want large artifacts streamed with bounded memory, and the OFC to keep serving what it can when the blob store is down.

## Out of Scope
- Any public way to add artifacts: upload, publication and ingest (PROJ-5, PROJ-6, PROJ-7); an operator import command
- Authentication, publisher provenance, id ownership and upload limits (PROJ-5)
- Type-specific metadata (e.g. a profile's `version` or `purpose`) and validation of artifact contents (PROJ-6, PROJ-7)
- Search across ids (PROJ-8)
- Withdrawal and legal deletion, including `410 Gone` (PROJ-12)
- Byte ranges (`Range`) and compression by the OFC
- Verifying digests on read; an operator command that re-hashes stored artifacts (e.g. `ofc verify`, a later feature)
- Removing unreferenced blobs left by interrupted writes
- The `storage` health component in `/readyz` and `/health` (PROJ-3)
- Latency measurements at 1 million reports (PROJ-10)

## Acceptance Criteria

**Store**
- [ ] AC-1: Given bytes, an artifact type and a media type, when they are stored, then the store computes the SHA-256 digest over exactly the received bytes and keeps them write-once: `report`, `profile` and `definition` in PostgreSQL; `method`, `schema`, `schema-bundle`, `codelist`, `configuration` and `evidence` in the configured blob store (S3 or filesystem) under `sha256/<hex>`.
- [ ] AC-2: Given an artifact type that is not one of the nine above, when it is stored, then the store refuses it and nothing is stored.
- [ ] AC-3: Given the caller states an expected digest, when it differs from the computed digest, then nothing is stored and the store reports the mismatch.
- [ ] AC-4: Given a `report`, `profile` or `definition` larger than 1 MiB, when it is stored, then the store refuses it and nothing is stored.
- [ ] AC-5: Given an artifact of any type except `evidence`, when it is stored without an id, or with an id that is not an absolute URI or is longer than 2048 characters, then the store refuses it. Given an `evidence` artifact with an id, the store refuses it: evidence is held by digest only.
- [ ] AC-6: Given a digest already stored with the same artifact type and media type, when the same bytes are stored again under another id, then no bytes are written again and the id is added to the digest's ids; when they are stored again under an id they already have, nothing changes.
- [ ] AC-7: Given a digest already stored, when the same bytes are stored with a different artifact type or media type, then the store refuses it and the stored artifact is unchanged.
- [ ] AC-8: Given the same bytes are stored by two callers at the same time, then exactly one copy is kept and both calls succeed.
- [ ] AC-9: Given the blob is written but the database write fails, then the artifact is not visible through any endpoint.

**Bytes: `GET /artifacts/sha256/{hex}`**
- [ ] AC-10: Given a stored artifact, when its byte URL is requested, then the answer is `200` with exactly the stored bytes and the headers `Content-Type` (the stored media type), `Content-Length`, `ETag` and `Repr-Digest` (both from the SHA-256 digest), `Cache-Control: public, max-age=31536000, immutable`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: sandbox; default-src 'none'` and `Accept-Ranges: none`, and without a `Content-Encoding` other than `identity`.
- [ ] AC-11: Given a stored artifact, when the byte URL is requested with `HEAD`, then the answer has the same status and headers as `GET` and no body.
- [ ] AC-12: Given a request with `If-None-Match` equal to the artifact's ETag, then the answer is `304` without a body; with any other ETag, `200` with the full body.
- [ ] AC-13: Given a request with a `Range` header, then the header is ignored and the answer is `200` with the full body.
- [ ] AC-14: Given a digest the OFC does not hold, then the answer is `404` with a problem code, never other bytes.
- [ ] AC-15: Given a path digest that is not exactly 64 lowercase hexadecimal characters (e.g. uppercase), then the answer is `400` with a problem code, without a lookup.
- [ ] AC-16: Given an artifact in the blob store while the blob store is unreachable or does not answer within its time limit, then the answer is `503` with `Retry-After` and a problem code, and the event `blob_store.unavailable` is logged.
- [ ] AC-17: Given a database row whose object is missing from the blob store, then the answer is `500` with a problem code, and the event `artifact.bytes_missing` is logged at error level with the digest.

**Resolution: `GET /v1/artifacts/resolve?id=…&digest=…`**
- [ ] AC-18: Given the OFC holds the digest under the id, then the answer is `308` with `Location` pointing to `/artifacts/sha256/<hex>` and `Cache-Control: public, max-age=31536000, immutable`.
- [ ] AC-19: Given the pair is not held (the digest is held only under other ids, the id only with other digests, the digest is evidence, or neither is known), then the answer is `404` with a problem code.
- [ ] AC-20: Given `id` or `digest` is missing, `id` is not an absolute URI of at most 2048 characters, or `digest` is not 64 lowercase hexadecimal characters, then the answer is `400` with a problem code.

**Metadata: `GET /v1/artifacts/sha256/{hex}`**
- [ ] AC-21: Given a stored artifact, then the answer is `200` JSON with `digest` (`algorithm` `sha-256`, `value`), `size`, `mediaType`, `artifactType`, `storedAt` (RFC 3339, UTC), `ids` (the ids it is held under, sorted, at most 100, empty for evidence), `idsTruncated` (true if there are more) and `href` (the byte URL).
- [ ] AC-22: Given a digest the OFC does not hold, then `404` with a problem code; given a malformed digest, `400` with a problem code.

**Versions of an id: `GET /v1/artifacts?id=…`**
- [ ] AC-23: Given an id the OFC holds, then the answer is `200` JSON with the `ArtifactRef`s held for it, each with `id`, `digest`, `mediaType`, `size`, `artifactType`, `storedAt` and `href`, oldest first (`storedAt`, then digest).
- [ ] AC-24: Given more refs than `limit` (default 100, at most 1000), then the page ends with a `next` field and a `Link: <…>; rel="next"` header carrying an opaque cursor; following it returns the next page with no ref repeated or skipped, and the last page has neither.
- [ ] AC-25: Given an id the OFC does not hold, then the answer is `200` with an empty list. Given a missing or invalid id, a `limit` outside 1 to 1000, or a cursor that is malformed or belongs to another id, then `400` with a problem code.

**Contract, performance and memory**
- [ ] AC-26: Given `openapi.yaml`, then it describes every endpoint, response, header and problem code of this feature, and the E2E tests validate every response against it.
- [ ] AC-27: Given at least 100,000 stored artifacts in embedded PostgreSQL, then the query plan of every lookup this feature adds (by digest, by id + digest, by id with a cursor) uses an index and no sequential scan on the artifact tables.
- [ ] AC-28: Given the test environment with the OFC container at its 512 MB limit and a 256 MiB evidence object in MinIO, when it is downloaded four times at once, then all four downloads are byte-identical to the stored object, and afterwards the OFC container is still running and was not killed for lack of memory.
- [ ] AC-29: Given MinIO is stopped and PostgreSQL is up, when the OFC starts, then it starts and stays up (`/livez` answers `200`), and metadata, resolution, the versions list and the bytes of reports, profiles and definitions are served; only bytes from the blob store answer `503`. Readiness with the `storage` component is PROJ-3.
- [ ] AC-30: Given the blob store contract tests, then the same behaviour (write-once, streamed read, a missing object reported as missing) is tested against the filesystem store in every build and against MinIO in CI.
- [ ] AC-31: Given a filesystem store write is interrupted, then no partial file ever exists under its final `sha256/<hex>` name.
- [ ] AC-32: Given a new digest is stored, then the event `artifact.stored` is logged with digest, artifact type, size and storage location; no log line contains artifact bytes or blob store credentials.

## Edge Cases
- EC-1: An empty artifact (0 bytes) → stored and served like any other (`Content-Length: 0`, digest `e3b0c442…`).
- EC-2: A client disconnects during a download → the stream and its blob store connection are closed, nothing is logged above debug level, no resources leak.
- EC-3: An id with characters that need percent-encoding in `?id=` → the decoded value is compared exactly.
- EC-4: The same bytes stored first as `report`, then as `evidence` → refused (AC-7); the report stays as it is.
- EC-5: Wrong blob store credentials or a missing bucket → treated as "blob store unavailable" (`503`, AC-16), with an error-level log that names the cause and no credential.
- EC-6: `HEAD` for a digest the OFC does not hold → `404` without a body.
- EC-7: A digest held under more than 100 ids → `ids` lists the first 100 in sort order and `idsTruncated` is `true`.

## Technical Requirements (optional)
- Storage split, keys, write-once behaviour and the lazily created S3 client as in `docs/stack.md`; configuration names as in `docs/operations.md` (`OFC_BLOB_STORE`, `OFC_S3_*`, `OFC_S3_SECRET_ACCESS_KEY_FILE`, `OFC_BLOB_DIR`).
- `Location` and `href` are absolute URLs built from the configured public base URL (`OFC_PUBLIC_BASE_URL`); without one, root-relative paths.
- E2E tests seed the test environment's store directly through the store, not through an OFC endpoint; the test environment makes PostgreSQL and MinIO reachable for that.
- Problem responses follow `docs/design-system.md` (RFC 9457, stable `UPPER_SNAKE_CASE` codes).

## Open Questions
- [ ] _none_

## Product Decisions
- No public write path in this feature; tests seed the store directly. The first write path is PROJ-5's authenticated upload, so that no way in bypasses the gateway, id ownership and upload limits (2026-12-06).
- Resolution by id + digest answers with a permanent `308` redirect to the byte URL: the bytes, their headers and later the `410` of legal deletion live in one place (2026-12-06).
- Metadata per digest and the list of digests per id are part of this feature; search across ids stays with PROJ-8 (2026-12-06).
- A closed list of nine artifact types; type and media type are fixed per digest by the first store, so that the byte URL always serves one `Content-Type` and `artifactType` stays usable as a filter (2026-12-06).
- `HEAD` and `304` are supported; byte ranges are not: evidence files are small enough (off-engine caps them at 16 MiB). No compression by the OFC (2026-12-06).
- The store is trusted on read: digests are verified once when an artifact is stored, the storage is write-once, and §4.3 makes consumers verify. A measured SHA-256 pass costs about 0.45 ms per MiB, so this is a decision of principle, not of speed; an on-demand re-hash command is a later feature (2026-12-06).
- Ids are absolute URIs of at most 2048 characters, compared as exact strings without URI normalization, so that two different byte strings in signed documents are never treated as the same id. Evidence has no id; one digest may be held under several ids (2026-12-06).
- Performance is proven by `EXPLAIN` tests here; the latency budgets are measured at 1 million reports in PROJ-10. Streaming is proven by four concurrent 256 MiB downloads inside the 512 MB limit (2026-12-06).
- Revision after the `/to-factory` pre-check: AC-29 no longer states `/readyz`, because PROJ-3 makes `storage` critical and `/readyz` must then answer `503` while MinIO is down; it now checks that the OFC starts and stays up. AC-28 checks that the container is still running and was not killed for lack of memory, because the test environment has no restart policy and "not restarted" would also hold after an out-of-memory kill (2026-12-06).
