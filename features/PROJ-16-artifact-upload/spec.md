# PROJ-16: Upload of Evidence and Other Artifacts

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-4 (artifact store: the write-once store, the byte and metadata endpoints)
- PROJ-5 (gateway authentication, publisher role, id ownership and provenance in the store's write path)

## User Stories
- As a report issuer (e.g. an OFE pipeline) I want to upload the evidence files of a report before I publish the report so that its evidence `href`s point to bytes the catalogue holds.
- As a profile or definition publisher I want to upload the methods, schemas, schema bundles, codelists and configurations my documents pin so that evaluators can retrieve every pinned input from the catalogue.
- As a publisher I want an identical re-upload to succeed without changing anything so that my pipeline can retry safely.
- As the combined deployment I want size limits, a media-type allowlist and a bound on parallel uploads so that uploads cannot exhaust memory, disk or the blob store, and active content never enters the catalogue.

## Out of Scope
- Reports (PROJ-7), profiles and definitions (PROJ-6)
- Checking the contents of an upload (e.g. whether JSON parses or a zip opens); malware scanning
- Several artifacts in one request (multipart, archives unpacked by the OFC), resumable uploads, byte ranges
- Uploading by URL (the OFC fetching bytes from elsewhere)
- Compressed uploads (`Content-Encoding`)
- Deleting, replacing or withdrawing artifacts (PROJ-12)
- Rate limiting and per-publisher quotas (gateway)
- Removing evidence that no report references, or blobs left by interrupted writes
- Upload forms on the web pages (the pages stay read-only)

## Acceptance Criteria

**Upload**
- [ ] AC-1: Given a publisher's token (PROJ-5) and `POST /v1/artifacts?artifactType=<type>&id=<id>` with one of the six types `method`, `schema`, `schema-bundle`, `codelist`, `configuration`, `evidence`, a `Content-Type` on that type's allowlist (AC-10) and a body within that type's size limit (AC-9), when the bytes are new, then they are stored exactly as received under their SHA-256 digest with the `Content-Type` value as media type, and the answer is `201` with `Location: /v1/artifacts/sha256/<hex>` and the digest's metadata JSON as body (the fields of PROJ-4 AC-21 and PROJ-5 AC-20); `GET /artifacts/sha256/<hex>` then serves exactly the uploaded bytes.
- [ ] AC-2: Given the digest is already held with the same type and media type, when it is uploaded under an id it is not yet held under, then the id is added and the answer is `201`; when nothing new would be recorded (the same id again, or evidence again), then the answer is `200` with the same `Location` and body, and nothing is written.
- [ ] AC-3: Given `evidence`, then it is uploaded without `id`; with an `id` the answer is `400`. Given one of the other five types without `id`, or with an `id` that is not an absolute URI of at most 2048 characters, then the answer is `400`.
- [ ] AC-4: Given a `Content-Digest` header with a `sha-256` member, when it differs from the digest of the received bytes, then the answer is `422` and nothing is stored; when it matches, the upload goes on. Members of other algorithms are ignored; a header that is not a valid RFC 9530 dictionary is `400`.
- [ ] AC-5: Given `artifactType` is missing, given twice, or not one of the nine type names, then the answer is `400`; given `report`, `profile` or `definition`, then the answer is `422` with a problem code saying that this endpoint does not accept the type. `id` given twice is `400`.

**Authorization and ownership**
- [ ] AC-6: Given no gateway is configured, an invalid or missing token, an unavailable gateway JWKS, or a valid token without the publisher role, then the answer is `503` (PROJ-5 AC-2), `401` (PROJ-5 AC-5), `503` with `Retry-After` (PROJ-5 AC-9) or `403` with its own problem code, and nothing is read from the body or stored.
- [ ] AC-7: Given an `id` owned by another publisher (PROJ-5 AC-15), including an id without an owner from before PROJ-5 (PROJ-5 EC-8), then the answer is `403` with a problem code different from that of AC-6, and nothing is stored. Given an id the OFC does not hold, then the uploader becomes its owner (PROJ-5 AC-14).
- [ ] AC-8: Given the `id` already holds digests of another artifact type (PROJ-5 AC-18), or the digest is already held with another artifact type or media type (PROJ-4 AC-7), then the answer is `409` with a problem code per case, and nothing changes.

**Limits**
- [ ] AC-9: Given the size limits per type, configurable as `OFC_UPLOAD_MAX_BYTES_<TYPE>` (e.g. `OFC_UPLOAD_MAX_BYTES_SCHEMA_BUNDLE`), with the defaults evidence 16 MiB, schema-bundle 64 MiB, codelist 16 MiB, method 4 MiB, schema 4 MiB and configuration 1 MiB: when `Content-Length` announces more than the limit, then the answer is `413` before the body is read; when a body without `Content-Length` passes the limit, then the upload is refused with `413` as soon as it does, and nothing is stored. A body of exactly the limit is accepted.
- [ ] AC-10: Given the media-type allowlist per type, configurable as `OFC_UPLOAD_MEDIA_TYPES_<TYPE>` (comma-separated), with these defaults:
  - evidence: `application/json`, `application/ld+json`, `application/geo+json`, `text/csv`, `text/plain`, `application/xml`, `application/pdf`, `application/zip`, `application/gzip`, `image/png`, `image/jpeg`
  - method: `text/markdown`, `text/plain`, `application/pdf`, `application/json`
  - schema: `application/schema+json`, `application/json`, `application/xml`, `text/turtle`, `application/ld+json`
  - schema-bundle: `application/zip`, `application/gzip`, `application/json`
  - codelist: `application/json`, `text/csv`, `application/xml`, `text/turtle`, `application/ld+json`
  - configuration: `application/json`, `application/yaml`, `text/plain`

  then a `Content-Type` whose `type/subtype` (compared case-insensitively) is on the list of its type is accepted, with any parameters, and stored exactly as sent; any other `Content-Type`, or none, is `415` before the body is read.
- [ ] AC-11: Given `text/html`, `application/xhtml+xml`, `image/svg+xml`, `text/javascript`, `application/javascript` or `application/ecmascript`, then an upload with it is `415` for every type, and an `OFC_UPLOAD_MEDIA_TYPES_<TYPE>` setting that contains one of them makes `ofc serve` exit with code `2` and name the setting.
- [ ] AC-12: Given a `Content-Encoding` other than `identity`, then the answer is `415` before the body is read, and nothing is stored.
- [ ] AC-13: Given `OFC_UPLOAD_CONCURRENCY` uploads (default 4) are in progress, when another one arrives, then it is answered `503` with `Retry-After` without reading its body; once an upload finishes, the next one is accepted.
- [ ] AC-14: Given a size limit that is not a positive whole number of bytes, an empty allowlist, an entry that is not a media type, or a concurrency limit below 1, then `ofc serve` exits with code `2` and names the setting.
- [ ] AC-15: Given an upload that sends no bytes for 30 seconds, sends fewer bytes than its `Content-Length`, or whose client disconnects, then it is aborted, nothing is stored, its temporary file is deleted, and `artifact.upload_aborted` is logged at info level without any bytes.

**Failures**
- [ ] AC-16: Given the blob store is unavailable during an upload, then the answer is `503` with `Retry-After` and a problem code, nothing becomes visible through any endpoint, and the temporary file is deleted.
- [ ] AC-17: Given any refused or failed upload, then no temporary file of it remains afterwards.

**Contract, memory and logs**
- [ ] AC-18: Given `openapi.yaml`, then it describes `POST /v1/artifacts` with the bearer security scheme, its parameters and headers, the request body, the size limits and allowlists per type, every response and every problem code of this feature, and the E2E tests validate every response against it.
- [ ] AC-19: Given the test environment with the OFC container at its 512 MB limit, when four 64 MiB schema bundles with different bytes are uploaded at the same time, then all four answer `201`, each downloads byte-identical to what was uploaded, and afterwards the OFC container is still running and was not killed for lack of memory.
- [ ] AC-20: Given the E2E tests in the test environment with gateway tokens as in PROJ-5, then they cover an upload of each of the six types, an identical re-upload (`200`), a new id for a known digest (`201`), another publisher's id (`403`), a token without the role (`403`), a type conflict (`409`), a body over the limit with and without `Content-Length` (`413`), a media type off the list (`415`), a digest mismatch (`422`) and a `report` sent to this endpoint (`422`), and every stored upload downloads byte-identical.
- [ ] AC-21: Given an upload, then its outcome is logged: `artifact.uploaded` with `publisher`, digest, artifact type, size and whether it was stored, an id was added or nothing changed; or `artifact.upload_rejected` with `publisher` (when known) and the problem code. No log line contains artifact bytes, tokens or the query string (and so no id).
- [ ] AC-22: Given `docs/operations.md`, then it lists the final upload settings with their defaults, states the worst-case temporary space (concurrency × the largest size limit, 256 MiB by default) and that the temporary directory needs that much room outside the container's memory limit (disk, or a tmpfs sized for it beyond the 512 MB), and replaces the proposed "upload limits" configuration line.

## Edge Cases
- EC-1: An empty body (`Content-Length: 0`) → stored like any other artifact (digest `e3b0c442…`), `201` or `200`.
- EC-2: A client sends `Expect: 100-continue` with an upload that will be refused for its token, role, parameters, size or media type → it gets the refusal before it sends the body.
- EC-3: Two publishers upload under the same new id at the same time → one gets `201` and owns the id, the other gets `403` (PROJ-5 AC-16).
- EC-4: The same publisher uploads the same bytes under the same id twice at the same time → both succeed (`201` or `200`), one copy is stored (PROJ-4 AC-8).
- EC-5: Bytes first uploaded as `application/json; charset=utf-8`, then the same bytes as `application/json` → `409` (the media type is fixed per digest, PROJ-4 AC-7).
- EC-6: An `id` with characters that need percent-encoding → decoded and compared exactly (PROJ-4 EC-3).
- EC-7: A `multipart/form-data` body → `415` (not on any list); the OFC never unwraps it.
- EC-8: A schema bundle that contains HTML files → stored as uploaded (opaque bytes) and served with the sandbox headers of PROJ-4 AC-10.
- EC-9: A `Content-Digest` with only a `sha-512` member → treated as if no expected digest was given.
- EC-10: The temporary directory runs out of space during an upload → `503` with `Retry-After`, nothing stored, the partial temporary file deleted, logged at error level.
- EC-11: A configured allowlist entry with parameters (e.g. `text/plain; charset=utf-8`) → `ofc serve` exits with code `2`: entries are `type/subtype` only.

## Technical Requirements (optional)
- Uploads go through PROJ-4's `ArtifactStore` with PROJ-5's publisher context; the bytes stream through a temporary file while the digest is computed (PROJ-4 design), so memory use does not depend on the upload size.
- Problem responses follow `docs/design-system.md` (RFC 9457, one `UPPER_SNAKE_CASE` code per cause); `Location` and `href` follow `OFC_PUBLIC_BASE_URL` as in PROJ-4.
- Settings are `ofc serve` options with their `OFC_…` variables, like the existing options.
- The E2E tests reuse PROJ-5's test gateway (keys generated at test time, no private key committed).

## Open Questions
- [ ] _none_

## Product Decisions
- Uploaded bytes are opaque: the OFC checks size, media type and digest, not contents, because type and media type are the publisher's claim and consumers verify by digest. One artifact per request (2026-12-06).
- `POST /v1/artifacts` with the raw bytes as body, type and id as query parameters, the media type from `Content-Type` and an optional `Content-Digest`, so that what arrives is exactly what is stored. `201` when something new is recorded, `200` for an identical re-upload, both with the metadata (2026-12-06).
- Size limits per type, because evidence, schema bundles and configurations differ by orders of magnitude; defaults 16/64/16/4/4/1 MiB (evidence, schema bundle, codelist, method, schema, configuration), evidence as in the off-engine (2026-12-06).
- At most 4 uploads at once by default, so that the temporary space stays bounded (256 MiB at the default limits); the temporary directory must not take that from the container's memory (2026-12-06).
- Media-type allowlists per type with defaults, replaceable by configuration; HTML, XHTML, SVG and JavaScript are always refused because they are active content, even though the byte URL is sandboxed (2026-12-06).
- Status codes follow the design guide and PROJ-4: `400` for parameters, `422` for a refused type or a digest mismatch, `409` for conflicts with what is stored, `413`/`415` for limits, `403` for role and ownership, `503` for unavailable dependencies and too many uploads; every check that does not need the bytes runs before the body is read (2026-12-06).
