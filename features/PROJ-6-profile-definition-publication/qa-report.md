# QA Report: PROJ-6 Profile and Definition Publication (#32)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** the head of `factory/32` (rebased onto `main` with PROJ-7)

## Result
**Production-ready:** Yes
- Acceptance criteria: 19 of 19 passed (AC-18 locally against the runnable JAR; the CI test environment runs it against the image)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one High bug found and fixed during QA, see below)

## Test setup
- `./mvnw -B verify`: format, Error Prone + NullAway, `-Werror`, all unit and integration tests on embedded PostgreSQL, ArchUnit, JaCoCo gates.
- E2E (`off-catalogue-e2e`) locally against the runnable `ofc.jar` (`-Xmx160m`) with embedded PostgreSQL, the file blob store and the test gateway (keys generated at test time, JWKS on port 8099): `PublicationE2EIT`, `UploadE2EIT`, `OperationsE2EIT` green. The E2E tests that seed PostgreSQL/MinIO directly or control containers run only in the CI test environment.

## Acceptance Criteria
- ✅ AC-1: a definition is stored exactly as received as `definition` under its `id`, media type `application/json`; `201`, `Location: /v1/artifacts/sha256/<hex>`, metadata with `definition` (`id`, `version`, `name`, `kind`) (`DocumentPublicationTest.storesADefinitionExactlyAsReceivedWithItsSummary`, `PublicationRoutesTest.publishesDefinitionsAndAProfileAndServesThemExactly`, E2E).
- ✅ AC-2: off-core's refusals (structure, `INVALID_SCHEMA`, `UNRESOLVABLE_SCHEMA_REFERENCE`) → `422 INVALID_DEFINITION` with `violations` (`code`, `pointer`, `message`) unchanged; pointers point into the document (`/parameterSchema…`, off-core's entry-index prefix removed); nothing stored (`refusesADefinitionOffCoreRefuses`, `refusesAnExternalSchemaReferenceWithAPointerIntoTheDocument`, `passesOffCoresViolationsThroughUnchanged`).
- ✅ AC-3: a profile whose pins are held and whose requirements fit → `201` with `profile` (`id`, `version`, `name`, `purpose.id`) (`storesAProfileWhoseRequirementsFitTheirDefinitions`, route test, E2E).
- ✅ AC-4: pins that are unknown, another version, held under another id, or held as another type → `422 UNRESOLVED_DEFINITION` with one entry per requirement at `/requirements/<i>/statement/definition`; nothing stored (`refusesPinsTheCatalogueDoesNotHoldWithThatIdAndDigest`, route test, E2E).
- ✅ AC-5: `SCHEMA_VIOLATION`, `VALUE_TYPE_MISMATCH`, `UNIT_MISMATCH` for all requirements in one `422 INVALID_PROFILE` (`refusesRequirementsThatDoNotFitTheirDefinitions`, route test, E2E for `SCHEMA_VIOLATION`).
- ✅ AC-6: missing `purpose`, duplicate requirement ids, unknown extension members → `422 INVALID_PROFILE` (`refusesAProfileStructureOffCoreRefuses`).
- ✅ AC-7: identical re-publish → `200`, same `Location` and body, no row written (`theSameBytesAgainChangeNothing`, `anIdenticalRePublishIs200WithTheSameAnswer`, E2E).
- ✅ AC-8: other bytes under a held `id` + `version`, also only a trailing space or newline → `409 VERSION_TAKEN`, nothing stored (`aTakenVersionRefusesOtherBytesEvenIfOnlyTheFormattingDiffers`, route test, E2E).
- ✅ AC-9: new version by the owner → `201`; another publisher → `403 ID_OWNED_BY_ANOTHER_PUBLISHER` (also for identical bytes); id of another type → `409 CONFLICTING_ID_TYPE`; a new id makes the caller its owner (`aNewVersionIsANewDigestUnderTheSameId`, `anotherPublishersIdIsRefusedAlsoForIdenticalBytes`, `anIdOfAnotherTypeIsRefused`, route test, E2E). `ID_WITHOUT_OWNER` uses the same store check as PROJ-16.
- ✅ AC-10: two different documents with the same new `id` + `version` in parallel → exactly one `201`-equivalent store and one `VERSION_TAKEN`, one row (5 rounds, `ofTwoDocumentsWithTheSameNewVersionExactlyOneIsStored`); backed by the unique key on `id` + `version` in the store's transaction.
- ✅ AC-11: `version` of 256 characters → `422 VERSION_TOO_LONG` (255 accepted); `id` of 2049 characters → `422 ID_NOT_ACCEPTED` (2048 accepted); versions compared exactly (`1.0`, `1.0.0`, `1.0 ` are three versions).
- ✅ AC-12: `text/json`, `application/ld+json`, other charsets or parameters, missing `Content-Type` → `415 UNSUPPORTED_MEDIA_TYPE`; `Application/JSON; Charset="UTF-8"` accepted; `Content-Encoding: gzip` → `415`; `Content-Length` over 1 MiB → `413` before the body (raw socket with `Expect: 100-continue`); chunked body → `413` as soon as it passes 1 MiB; `Content-Digest` invalid → `400`, mismatch → `422 DIGEST_MISMATCH`, match → stored; a body shorter than its `Content-Length` → aborted, nothing stored.
- ✅ AC-13: no token → `401`, token without role → `403 PUBLISHER_ROLE_REQUIRED`, no gateway → `503` without `Retry-After`, unusable gateway JWKS → `503` with `Retry-After` (`refusesCallersWithoutValidTokenOrRole`, `anUnavailableGatewayJwksIs503WithRetryAfter`).
- ✅ AC-14: metadata of definitions and profiles carries `definition` / `profile`; a schema's metadata has neither (`theVersionsListCarriesTheVersionOnlyForDocuments`).
- ✅ AC-15: versions list refs of definitions and profiles have `version`, other types none (same test, E2E).
- ✅ AC-16: `openapi.yaml` describes both endpoints with the bearer scheme, headers, body, every response, the six new problem codes, `violations`, `definition`, `profile` and `version`; `OpenApiDocumentTest` checks validity, paths, security and the problem-code list; every response of `PublicationRoutesTest` and the E2E test is validated against it.
- ✅ AC-17: with 100,000 artifacts, `EXPLAIN` of the digest of an `id` + `version` (unique key), the summary of a digest (primary key), the bytes of a pinned definition (id and artifact keys) and the versions list with the new join shows index scans only (`ArtifactQueriesExplainTest`).
- ✅ AC-18: `PublicationE2EIT`: two definitions and a profile pinning them (`201` each), identical re-publish (`200`), unknown definition (`422`), `parameterSchema` violation (`422 SCHEMA_VIOLATION`), taken version (`409`), new version (`201`), another publisher (`403`), `version` in the versions list, byte-identical download of every stored document. Green locally against the JAR; runs in CI against the image.
- ✅ AC-19: `definition.published` / `profile.published` with `digest`, `outcome` (`stored`, `unchanged`) and `publisher`; `publication.rejected` with `endpoint`, `code`, the distinct violation codes and `publisher` once known; no document, id, token or query string in any line (`logsNeitherDocumentsNorTokensNorIds`, server log of the local E2E run).

## Edge Cases
- ✅ EC-1: a definition to `/v1/profiles` and a profile to `/v1/definitions` → `422` with `INVALID_ENUM_VALUE` at `/type`.
- ✅ EC-2: a new definition version leaves the profile and its pinned digest untouched (`aNewDefinitionVersionLeavesTheProfileUnaffected`).
- ✅ EC-3: several requirements pinning the same definition → accepted; the definition is looked up once (a map keyed by the pin).
- ✅ EC-4: external `$ref` in `parameterSchema` → `422 UNRESOLVABLE_SCHEMA_REFERENCE`.
- ✅ EC-5: expected value outside the definition's `range` → accepted.
- ✅ EC-6: re-publish with `charset=utf-8` → `200`, stored media type stays `application/json`.
- ✅ EC-7: duplicate member, byte order mark, trailing comma → `422` (`refusesStrictJsonViolations`, route test with `DUPLICATE_MEMBER`).
- ✅ EC-8: a definition id used for a profile → `409 CONFLICTING_ID_TYPE`.

## Bugs
- **B-1 (High, fixed):** the runnable JAR did not contain `com.networknt:json-schema-validator`, which off-core needs at runtime to check a `parameterSchema`: every definition publication ended in a `500`. Cause: the server POM declared the library with test scope, which overrode off-core's compile-scope dependency. The unit tests could not see it (test classpath); found by the local E2E run against the JAR. Fixed in `b43f359` (compile scope); E2E green afterwards.

## Security
- Writes need a valid gateway token with the publisher role; token, role and headers are checked before the body is read. Ownership and type lock are checked early and again in the store's transaction.
- Input: at most 1 MiB, strict JSON through off-core, no external `$ref` resolution, no network access while checking.
- Logs carry codes, digests and the quoted `sub` only; problem `violations` go to the publisher who sent the document (off-core messages may quote values of that document).
- Residual risk (no finding): these endpoints have no concurrency slot like PROJ-16; each authenticated request holds up to 1 MiB plus off-core's parsed model in memory. Only gateway-authenticated publishers can send, as decided in the design.
- No API field, log event or problem text says "valid", "verified" or "trusted"; refusals say "off-core refuses".

## Automated Tests
- Unit/integration: `DocumentPublicationTest` (27), `PublicationRoutesTest` (23), `ArtifactQueriesExplainTest` (3 new), `OpenApiDocumentTest` (updated).
- E2E: `PublicationE2EIT` (1 scenario covering AC-18).

## Screenshots
None: the feature has no pages.
