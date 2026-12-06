# PROJ-6: Profile and Definition Publication

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-4 (artifact store: profiles and definitions stored as bytes in PostgreSQL, the byte, metadata and versions endpoints)
- PROJ-5 (gateway authentication, publisher role, id ownership, one artifact type per id, provenance)

## User Stories
- As a definition publisher (e.g. a standards team) I want to publish versioned assertion definitions so that profiles and reports can pin them and evaluators can retrieve them.
- As a profile publisher (e.g. a community or sponsor) I want to publish a versioned fitness profile and have it refused if its requirements don't fit the definitions they pin so that no broken profile reaches evaluators.
- As an evaluator or agent I want every published version to stay exactly as it was so that a decision made with a pinned profile can be reproduced later.
- As a reader I want to find the digest of a given profile or definition version so that I can pin it.

## Out of Scope
- Authoring or editing profiles and definitions (they are written elsewhere and only published here)
- Several documents in one request (e.g. a profile together with its definitions)
- Requiring a definition's `dependencies` or a profile's method pins to be held in the catalogue
- Version ordering, "latest version" or semantic versioning
- Definition plug-ins (domain-specific checks beyond off-core's generic ones)
- Search by purpose or by definition used (PROJ-8); pages (PROJ-15)
- Withdrawal and legal deletion (PROJ-12)

## Acceptance Criteria

**Definitions**
- [ ] AC-1: Given a publisher's token (PROJ-5) and `POST /v1/definitions` with `Content-Type: application/json` and a body of at most 1 MiB that off-core reads as an `AssertionDefinition` and whose `parameterSchema` compiles, when the bytes are new, then they are stored exactly as received as artifact type `definition` under the document's `id`, with media type `application/json`, and the answer is `201` with `Location: /v1/artifacts/sha256/<hex>` and the digest's metadata JSON (PROJ-4 AC-21, PROJ-5 AC-20) including a `definition` object with `id`, `version`, `name` and `kind`.
- [ ] AC-2: Given off-core refuses the definition (its structure, or a `parameterSchema` that does not compile, e.g. `INVALID_SCHEMA` or `UNRESOLVABLE_SCHEMA_REFERENCE`), then the answer is `422` with off-core's violations passed through unchanged (`code`, JSON Pointer `pointer`, `message`), and nothing is stored.

**Profiles**
- [ ] AC-3: Given `POST /v1/profiles` with a body that off-core reads as a `FitnessProfile`, whose requirements all pin definitions the OFC holds (AC-4) and pass off-core's requirement check against them (AC-5), when the bytes are new, then they are stored exactly as received as artifact type `profile` under the document's `id`, with media type `application/json`, and the answer is `201` with `Location` and the metadata including a `profile` object with `id`, `version`, `name` and `purpose` (with its `id`).
- [ ] AC-4: Given a requirement whose `statement.definition` names an `id` + digest that the OFC does not hold as a definition (unknown, held under another id, held as another type, or another version of the same id), then the answer is `422` with a problem code for an unresolved definition and the pointer `/requirements/<i>/statement/definition` for every such requirement, and nothing is stored.
- [ ] AC-5: Given every pinned definition is held, when a requirement's `parameters` violate the definition's `parameterSchema`, or its expected value has the wrong type or unit, then the answer is `422` with off-core's violations (e.g. `SCHEMA_VIOLATION`, `VALUE_TYPE_MISMATCH`, `UNIT_MISMATCH` at `/requirements/<i>/…`) for all requirements, and nothing is stored.
- [ ] AC-6: Given off-core refuses the profile's structure (e.g. a missing `purpose`, duplicate requirement `id`s, extension members off-core does not accept), then the answer is `422` with off-core's violations, and nothing is stored.

**Versions and ownership**
- [ ] AC-7: Given the same bytes are already stored, when they are published again, then the answer is `200` with the same `Location` and body, and nothing is written.
- [ ] AC-8: Given an `id` + `version` the OFC already holds, when different bytes with that `id` and `version` are published (also when they differ only in formatting), then the answer is `409` with a problem code for a taken version, and nothing is stored.
- [ ] AC-9: Given a new `version` under an id the caller owns, then it is stored as a new digest under that id (`201`); under an id owned by another publisher or without an owner, `403` (PROJ-5 AC-15, EC-8); under an id that holds another artifact type, `409` (PROJ-5 AC-18). A new id makes the caller its owner (PROJ-5 AC-14).
- [ ] AC-10: Given two different documents with the same new `id` and `version` are published at the same time, then exactly one is stored (`201`) and the other is refused with `409`.
- [ ] AC-11: Given a `version` longer than 255 characters or an `id` longer than 2048 characters, then the answer is `422`, and nothing is stored. Versions are compared as exact strings.

**Request rules**
- [ ] AC-12: Given a `Content-Type` whose `type/subtype` is not `application/json` (compared case-insensitively; only a `charset=utf-8` parameter is allowed) or a `Content-Encoding` other than `identity`, then `415`; given `Content-Length` above 1 MiB, then `413` before the body is read, and a body without `Content-Length` is refused with `413` as soon as it passes 1 MiB; a `Content-Digest` is handled as in PROJ-16 AC-4. In each case nothing is stored.
- [ ] AC-13: Given no gateway, an invalid or missing token, an unavailable gateway JWKS, or a token without the publisher role, then the answer is as in PROJ-16 AC-6 (`503`, `401`, `503` with `Retry-After`, `403`) without reading the body.

**Read endpoints**
- [ ] AC-14: Given a stored definition or profile, then its metadata (`GET /v1/artifacts/sha256/{hex}`) has the `definition` or `profile` object of AC-1 or AC-3; the metadata of other types has neither.
- [ ] AC-15: Given the versions list of an id (`GET /v1/artifacts?id=…`), then each ref of a definition or profile has `version`; refs of other types have none.

**Contract, performance and logs**
- [ ] AC-16: Given `openapi.yaml`, then it describes both endpoints with the bearer security scheme, the request bodies, every response and problem code of this feature, and the new `definition`, `profile` and `version` fields, and the E2E tests validate every response against it.
- [ ] AC-17: Given at least 100,000 stored artifacts in embedded PostgreSQL, then the query plan of every lookup this feature adds (e.g. the digest of an `id` + `version`, whether an `id` + digest is held as a definition) uses an index and no sequential scan.
- [ ] AC-18: Given the E2E tests in the test environment with gateway tokens as in PROJ-5, then they cover: publishing two definitions and a profile that pins them (`201` each), an identical re-publish (`200`), a profile pinning an unknown definition (`422`), a requirement violating its definition's `parameterSchema` (`422 SCHEMA_VIOLATION`), a taken version (`409`), a new version (`201`), another publisher's id (`403`), the `version` in the versions list, and a byte-identical download of every stored document.
- [ ] AC-19: Given a publication, then its outcome is logged: `definition.published` or `profile.published` with `publisher`, digest and whether it was stored or unchanged; or `publication.rejected` with `publisher` (when known) and the problem or violation codes. No log line contains the document, a token or a query string.

## Edge Cases
- EC-1: A definition sent to `POST /v1/profiles` (or a profile to `POST /v1/definitions`) → `422` (off-core: wrong `type`).
- EC-2: A profile pins a definition the OFC holds, then the definition's owner publishes a new version → the profile is unaffected: it pins the old digest, which stays.
- EC-3: Several requirements pin the same definition → it is looked up once; every requirement is checked against it.
- EC-4: A definition whose `parameterSchema` refers to an external schema by `$ref` → `422` as off-core decides (`UNRESOLVABLE_SCHEMA_REFERENCE`).
- EC-5: A profile whose expected value lies outside the definition's `range` → accepted (off-core: not a violation).
- EC-6: The same document re-published with `Content-Type: application/json; charset=utf-8` → `200`; the stored media type stays `application/json`.
- EC-7: A JSON document with a duplicate member name, a byte order mark or a trailing comma → `422` (off-core's strict JSON).
- EC-8: A definition `id` that is also used as a profile `id` → `409` (one artifact type per id).

## Technical Requirements (optional)
- off-core 0.1.0 (released, from Maven Central) does all document checks: `AssertionDefinition.read`, `FitnessProfile.read`, `SupportedDefinitions` (generic entries without plug-ins) for compiling a `parameterSchema` and for `checkRequirements`. The OFC only finds the pinned definitions in its store.
- The `id` + `version` uniqueness and the ownership check happen in the transaction that stores the document, backed by a unique constraint (`docs/stack.md`).
- PROJ-8 later adds its indexes (purpose, definitions used) to the same publication.

## Open Questions
- [ ] _none_

## Product Decisions
- Everything is checked by off-core: the structure of both documents, a definition's compilable `parameterSchema`, and a profile's requirements against the definitions they pin. Only the definitions pinned by requirements must be held in the catalogue; a definition's `dependencies` and method pins may live elsewhere (2026-12-06).
- One document per request: definitions are published first, then the profile. Definitions are artifacts of their own that other profiles reuse, and idempotent re-publishing lets a pipeline publish "all definitions, then the profile" and retry safely (2026-12-06).
- An `id` + `version` names exactly one digest. Any byte difference under a taken version is `409`, also formatting, because pins are byte digests. Versions are opaque strings without ordering (2026-12-06).
- `POST /v1/definitions` and `POST /v1/profiles` with the raw JSON; `201` or `200` with the metadata. The metadata carries a `definition` or `profile` object, and the versions list carries `version`, so that people can find the digest of a version before search exists (2026-12-06).
