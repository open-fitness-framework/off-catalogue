# Design: PROJ-6 Profile and Definition Publication

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- publication
|   +-- DocumentPublication      reads the document with off-core, checks it, finds the pinned
|   |                            definitions, then hands the bytes to the store
|   +-- PublicationRejectedException   a refusal with its problem code and off-core's violations
|   +-- PublicationResult        digest, outcome (stored / unchanged), the document's summary
+-- store
|   +-- ArtifactStore            new: the version of a profile or definition is written in the
|   |                            same transaction as the bytes, the owner and the type lock;
|   |                            lookups "summary of a digest", "definition bytes of id + digest"
|   +-- StoreRequest             new optional part: the document summary (id, version, name,
|   |                            kind or purpose)
|   +-- DocumentSummary          id, version, name, kind (definition), purpose id (profile)
+-- db/migration V4              the published-version table with its unique id + version

off-catalogue-server
+-- PublicationRoutes            POST /v1/definitions and POST /v1/profiles: order of checks,
|                                answer, logs
+-- ArtifactRoutes               metadata with `definition` / `profile`, versions with `version`
+-- ProblemException / Problems  problem responses can carry a `violations` list
+-- openapi.yaml                 both endpoints, every response and problem code, the new fields

off-catalogue-e2e
+-- PublicationE2EIT             the cases of AC-18 against the built image with the test gateway
```

## B) Data Model

**Published version** (new table, one row per stored profile or definition):
- digest (key): one document, one row
- id and version (unique together): one `id` + `version` names exactly one digest
- name
- kind (`test` / `measurement`, definitions only)
- purpose id (profiles only)

Linked to the existing id table (the id + digest pair must be held). Rows are never changed.

The bytes themselves stay where PROJ-4 puts profiles and definitions: in the artifact table, as received, media type `application/json`. Owner, type lock and provenance stay in the PROJ-5 tables.

Lookups this feature adds, each with an index and an `EXPLAIN` test:
- the digest held for an `id` + `version` (the unique key)
- the summary of a digest (the key), for the metadata and the versions list
- whether an `id` + digest is held as a definition, with its bytes (keys of the id and artifact tables)

Stored in: PostgreSQL (existing database `db`).

## C) Technical Decisions

- **off-core does every document check** (0.1.0 from Maven Central): `AssertionDefinition.read` and `FitnessProfile.read` with strict JSON. A definition's `parameterSchema` is compiled by building a `SupportedDefinitions` set with one "generic only" entry for the new definition itself. off-core reports those violations behind an entry index (`/0/parameterSchema/…`); the index is removed, so the pointer is relative to the document, as for every other violation.
- **Profiles:** the distinct pinned definitions (EC-3: each looked up once) are read from the store by exact `id` + digest, held under that id and with artifact type `definition`. A pin that is not found (unknown, other id, other type, other version) gives `422 UNRESOLVED_DEFINITION` with one entry per requirement at `/requirements/<i>/statement/definition`. Otherwise all found definitions form one `SupportedDefinitions` set and off-core's `checkRequirements` runs; its violations (`SCHEMA_VIOLATION`, `VALUE_TYPE_MISMATCH`, `UNIT_MISMATCH`, …) are passed through unchanged as `422 INVALID_PROFILE`.
- **Order of checks**, each refusal ends the request and nothing is stored:
  1. gateway token and publisher role (PROJ-16: `503`, `401`, `503` + `Retry-After`, `403`), without reading the body;
  2. `Content-Encoding` other than `identity` → `415 UNSUPPORTED_CONTENT_ENCODING`; `Content-Type` not `application/json` (case-insensitive, only the parameter `charset=utf-8`) → `415 UNSUPPORTED_MEDIA_TYPE`; `Content-Length` above 1 MiB → `413 UPLOAD_TOO_LARGE`; a broken `Content-Digest` → `400 INVALID_CONTENT_DIGEST`;
  3. the body, read through PROJ-16's counting stream (stops at 1 MiB + 1 byte, also without `Content-Length`); a broken connection → `400 UPLOAD_INCOMPLETE`; then the digest check → `422 DIGEST_MISMATCH`;
  4. off-core structure (and the `parameterSchema` of a definition) → `422 INVALID_DEFINITION` / `INVALID_PROFILE`;
  5. lengths: `version` over 255 characters → `422 VERSION_TOO_LONG`, `id` over 2048 characters (or not an RFC 3986 absolute URI the store can hold) → `422 ID_NOT_ACCEPTED`;
  6. owner and type lock of the id (PROJ-5: `409 CONFLICTING_ID_TYPE`, `403 ID_OWNED_BY_ANOTHER_PUBLISHER`, `403 ID_WITHOUT_OWNER`), also for identical bytes from another publisher;
  7. the version: held with another digest → `409 VERSION_TAKEN`;
  8. profiles only: pinned definitions (`422 UNRESOLVED_DEFINITION`) and the requirement check (`422 INVALID_PROFILE`);
  9. the store; inside its transaction the owner, type lock and version are checked again.
  Checks 6 and 7 come before the expensive pin lookup, so a refused publisher costs nothing.
- **One `id` + `version`, one digest:** the store inserts the published-version row in the transaction that writes the bytes and the id. The unique key on `id` + `version` makes a second document with the same new version wait for the first transaction and then fail with `409 VERSION_TAKEN`; its whole transaction (bytes included) is rolled back (AC-10). Any byte difference is a different digest, so a reformatted document under a taken version is `409` too (AC-8).
- **Re-publishing:** the same bytes are already held under their id with the same version: `200`, same `Location` and body, nothing written (AC-7). A different `Content-Type` spelling (`; charset=utf-8`) changes nothing: the stored media type is always `application/json` (EC-6).
- **Problem responses with violations:** a `422` from off-core carries `violations`, a list of `code`, `pointer`, `message` exactly as off-core gave them. The OFC's own `422` codes (`UNRESOLVED_DEFINITION`, `VERSION_TOO_LONG`, `ID_NOT_ACCEPTED`) use the same list shape with their own code, so that a client reads every `422` the same way.
- **Answer:** `201` (new) or `200` (unchanged), `Location: /v1/artifacts/sha256/<hex>`, `Cache-Control: no-store` and the metadata JSON of the digest. The metadata gets a `definition` object (`id`, `version`, `name`, `kind`) or a `profile` object (`id`, `version`, `name`, `purpose` with its `id`); each versions-list ref of a profile or definition gets `version`. Other types get none of these.
- **Not a trust authority:** the fields say what a document *is* (`name`, `kind`, `purpose`), never that it was checked or is valid. The problem detail texts say "refused", never "invalid profile" in the sense of fitness.
- **Logs:** `definition.published` / `profile.published` with `publisher`, `digest` and `outcome` (`stored`, `unchanged`); `publication.rejected` with `endpoint`, `publisher` (once the token is checked), `code` and the distinct violation codes. Never the document, a token, the id or a query string.
- **Size and memory:** a document is at most 1 MiB and is held in memory while off-core reads it. These endpoints do not share PROJ-16's upload slots (the spec gives no `503` for them); the gateway token in front of them limits who can send.

## D) Dependencies

- `org.open-fitness-framework:off-core` 0.1.0 (already planned in `docs/stack.md`): strict JSON, the two document models, the `parameterSchema` compiler and the requirement check. It brings `com.networknt:json-schema-validator`, the version the parent POM already pins for the E2E tests.

## E) Backend Needed?

Yes: two write endpoints with the gateway check, off-core validation and the PostgreSQL store.

## F) Operations

- **New dependencies → health check:** none (PostgreSQL and the gateway JWKS are already covered).
- **New state → `state`:** none. One new table in the existing database `db`, backed up with it.
- **New secrets (names only):** none.
- **Configuration:** none (the 1 MiB limit is fixed by the storage rule for profiles and definitions).
- **Feature flag:** none (the gateway settings switch the write layer on, PROJ-5).

## Decision Log

- **Decision:** summary columns (name, kind, purpose id) stored at publication | **Alternative:** parse the stored bytes on every metadata read | **Trade-off:** one row more per document; metadata and the versions list stay simple key lookups without parsing up to 1 MiB of JSON (2026-12-06)
- **Decision:** `parameterSchema` compiled through `SupportedDefinitions` with one generic entry | **Alternative:** compile it with our own JSON Schema setup | **Trade-off:** exactly off-core's rules (codes, `$ref` handling); the entry-index prefix of its pointers has to be removed (2026-12-06)
- **Decision:** owner, type lock and taken version checked before the pinned definitions | **Alternative:** document checks first, ownership last | **Trade-off:** a publisher without rights gets `403`/`409` even for a broken profile; no pin lookups for refused callers (2026-12-06)
- **Decision:** OFC-own `422` codes use the same `violations` list as off-core's | **Alternative:** a separate `pointers` field | **Trade-off:** one shape for every `422`; the list's codes are off-core's names or the problem code itself (2026-12-06)
- **Decision:** no upload slots for these endpoints | **Alternative:** share PROJ-16's slots | **Trade-off:** no `503 TOO_MANY_UPLOADS` the spec does not name; up to 1 MiB per concurrent publication in memory, only for authenticated publishers (2026-12-06)

## Implementation

- **Core:** package `publication` with `DocumentPublication` (the order of checks, off-core calls, pin lookup), `PublicationRejectedException`, `PublicationViolation`, `PublicationResult`. The store got `DocumentSummary`, an optional summary in `StoreRequest`, the version row in its write transaction (new reasons `VERSION_TAKEN`, `INVALID_DOCUMENT`), `checkIdAccess` (the early owner and type-lock check), `digestOfVersion`, `summary`, `definitionContent`, and `version` in `ArtifactRef`. Migration `V6__published_version.sql` (V4 is the report table of PROJ-7 and V5 the issuer directory of PROJ-9, both merged meanwhile).
- **Server:** `PublicationRoutes` (`POST /v1/definitions`, `POST /v1/profiles`), `ProblemException`/`Problems` with the optional `violations` list, `ArtifactRoutes` with the `definition`/`profile` objects and `version`, six new problem codes (`VERSION_TAKEN`, `INVALID_DEFINITION`, `INVALID_PROFILE`, `UNRESOLVED_DEFINITION`, `VERSION_TOO_LONG`, `ID_NOT_ACCEPTED`), `openapi.yaml`.
- **Deviations from the plan:**
  - The id code is `ID_NOT_ACCEPTED` instead of "ID_TOO_LONG": besides the 2048-character limit it also covers an id off-core accepts but the store's RFC 3986 rule does not (e.g. non-ASCII characters), which would otherwise end as an internal error.
  - The server POM declared `json-schema-validator` with test scope, which kept it out of the runnable JAR although off-core needs it at runtime; found by the local E2E run against the JAR and fixed (compile scope).
  - A refused publication is logged with `endpoint` (`definition` / `profile`) in addition to `code`, so that the two endpoints can be told apart.
- **Verified locally:** `./mvnw -B verify` green with the coverage gates. E2E (`PublicationE2EIT`, `UploadE2EIT`, `OperationsE2EIT`) green against the runnable JAR (`-Xmx160m`) with embedded PostgreSQL, the file blob store and the test gateway; the E2E tests that seed PostgreSQL or MinIO directly or control containers need the CI test environment.
