# QA Report: PROJ-16 Upload of Evidence and Other Artifacts (#24)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `a8a810c` (code), CI run of the pull request for the test environment

## Result
**Production-ready:** Yes
- Acceptance criteria: 21 of 22 passed locally; AC-19 is verified by the CI run of the pull request (container test), locally only without the container (see below)
- Edge cases: 11 of 11 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## How it was tested
- `./mvnw -B verify` (enforcer, Spotless, Error Prone + NullAway, all unit and integration tests on embedded PostgreSQL, JaCoCo gates): green. Server 179 tests (line 96.9 %, branch 93.6 %), core 177 tests (unchanged, line 96.5 %, branch 88.5 %). New in the server: `UploadRoutesTest` (34 tests, the endpoint in the process against embedded PostgreSQL, the file blob store and a test gateway with keys generated at test time), `UploadServeTest`, `ContentDigestHeaderTest`, `UploadSettingsTest`, `LimitedUploadTest`.
- E2E suite (`off-catalogue-e2e`) run locally against the runnable `ofc.jar` started with **`-Xmx160m`**, with embedded PostgreSQL, the fake S3 server of the core tests and the test gateway (keys generated at test time, JWKS on port 8099): 35 tests green (8 in the new `UploadE2EIT`), the three container tests skipped (no Docker daemon in the factory). In the same setup a temporary test ran the AC-19 helper: four parallel 64 MiB schema bundles → four `201`, each downloaded byte-identical, the process stayed up, peak RSS about 200 MB, no `ofc-upload-*` file left in `/tmp`.
- The server log of that run contains no id, no URL with a query string and no token (`eyJ…`); the upload events are `artifact.uploaded … outcome=stored|id_added|unchanged` and `artifact.upload_rejected code=…`.

## Acceptance Criteria
- ✅ AC-1: each of the six types → `201`, `Location: /v1/artifacts/sha256/<hex>`, the metadata JSON of `GET /v1/artifacts/sha256/<hex>` (identical body), media type stored exactly as sent (also `application/JSON; charset=utf-8`), bytes downloaded identical (`UploadRoutesTest.uploadsEachTypeAndServesTheExactBytes`, `UploadE2EIT.uploadsEachOfTheSixTypes`).
- ✅ AC-2: known digest under a new id → `201` with both ids; the same id again and evidence again → `200`, same `Location` and body, no new row or blob (`anIdenticalReUploadIs200AndANewIdIs201`, `evidenceAgainAndAnEmptyBodyAreStoredOnce`, E2E).
- ✅ AC-3: evidence with `id` → `400 ID_NOT_ALLOWED`; other types without `id` → `400 MISSING_PARAMETER`; not an absolute URI or over 2048 characters → `400 INVALID_ARTIFACT_ID` (`refusesInvalidParametersWith400`).
- ✅ AC-4: wrong `sha-256` → `422 DIGEST_MISMATCH`, nothing stored, no temporary file; matching → stored; only other algorithms → ignored; not a valid dictionary, or a `sha-256` that is not a 32-byte byte sequence → `400 INVALID_CONTENT_DIGEST` (`checksTheContentDigest`, `ContentDigestHeaderTest`, E2E).
- ✅ AC-5: `artifactType` missing → `400 MISSING_PARAMETER`, twice or unknown (also wrong case) → `400 INVALID_ARTIFACT_TYPE`; `report`, `profile`, `definition` → `422 ARTIFACT_TYPE_NOT_ACCEPTED`; `id` twice → `400 INVALID_ARTIFACT_ID`.
- ✅ AC-6: no gateway → `503 GATEWAY_NOT_CONFIGURED` without `Retry-After`; missing or invalid token → `401 AUTHENTICATION_FAILED`; JWKS unavailable → `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`; no role → `403 PUBLISHER_ROLE_REQUIRED`. With `Expect: 100-continue` the refusal comes before `100 Continue`, so no body byte is read (`refusesCallersWithoutValidTokenOrRole`, `anUnavailableGatewayJwksIs503WithRetryAfter`, `sends100ContinueOnlyForAcceptedUploads`).
- ✅ AC-7: another publisher's id → `403 ID_OWNED_BY_ANOTHER_PUBLISHER`; an id without owner (row from before PROJ-5) → `403 ID_WITHOUT_OWNER`; nothing stored; a new id belongs to the uploader (the second publisher is refused) (`refusesAnotherPublishersIdAndAnIdWithoutOwner`, E2E).
- ✅ AC-8: id with another type → `409 CONFLICTING_ID_TYPE`; digest held with another type or media type → `409 CONFLICTING_DIGEST`; nothing changes (`refusesConflictsWith409`, E2E).
- ✅ AC-9: exactly the limit → `201`; `Content-Length` one byte over → `413 UPLOAD_TOO_LARGE` before the body (raw socket with `Expect: 100-continue`); chunked body over the limit (8 MiB against 64 bytes, and 1 MiB + 1 in E2E) → `413` as soon as it passes the limit, nothing stored, no temporary file; defaults 16/64/16/4/4/1 MiB (`UploadServeTest.theDefaultsAreTheDocumentedOnes`).
- ✅ AC-10: `type/subtype` compared case-insensitively with any parameters (`Text/Plain`, `application/JSON; charset=utf-8`), the value stored as sent; off the list, malformed or missing → `415 UNSUPPORTED_MEDIA_TYPE`; default lists as in the spec (`UploadSettingsTest`), configurable lists read (`UploadServeTest.readsEverySetting`).
- ✅ AC-11: the six active-content types → `415 ACTIVE_CONTENT_NOT_ACCEPTED` for every type (also `IMAGE/SVG+XML; charset=utf-8`), even if a list contained them; a setting with one of them → usage error naming the setting, `ofc serve` exit code `2` (`UploadServeTest.ofcServeExitsWithCode2AndNamesTheSetting`).
- ✅ AC-12: `Content-Encoding: gzip` → `415 UNSUPPORTED_CONTENT_ENCODING`; `identity` accepted.
- ✅ AC-13: with one slot, a second upload while the first waits for its body → `503 TOO_MANY_UPLOADS` with `Retry-After`; after the first finishes (`201`) the next is accepted (`refusesUploadsBeyondTheConcurrencyLimitUntilOneFinishes`).
- ✅ AC-14: size limits `0`, `-1`, `1.5`, `16MiB`, empty, too large; lists empty, `json`, with parameters, with active content; concurrency `0`, `-2`, `x` → usage error naming the setting for each of the six types (`UploadServeTest`).
- ✅ AC-15: no bytes for the idle time (1 s in the test server, 30 s configured), fewer bytes than `Content-Length` (client half-closes), client disconnect (reset mid-body) → aborted, nothing stored, no temporary file, `artifact.upload_aborted` at info level with a byte count only (`abortsAStalledUpload`, `abortsAnUploadShorterThanItsContentLength`, `abortsAnUploadWhoseClientDisconnects`).
- ✅ AC-16: blob store unavailable → `503 BLOB_STORE_UNAVAILABLE` with `Retry-After`, no metadata, no version, no temporary file; credential problems logged at error level (`anUnavailableBlobStoreIs503AndNothingBecomesVisible`).
- ✅ AC-17: no temporary file after `413`, `422`, `409`, `503` (blob store), aborted uploads and the success paths (assertions in the tests above).
- ✅ AC-18: `openapi.yaml` describes `POST /v1/artifacts` with the bearer scheme, parameters, headers, body, limits and allowlists per type, all responses and the 17 new problem codes; every response in `UploadRoutesTest` and the E2E suite is validated against it; the document is a valid OpenAPI 3.1 document listing every `ProblemCode` (`OpenApiDocumentTest`).
- ⏳ AC-19: `ContainersE2EIT.fourParallel64MiBUploadsStayInsideTheMemoryLimit` runs in the CI test environment (512 MB container): container state before and after (running, not OOM-killed, not restarted), four `201`, byte-identical downloads. Locally the same uploads ran green against the JAR at `-Xmx160m` (peak RSS ~200 MB). The OFC writes its temporary files to `/tmp` on the container's disk, not into memory.
- ✅ AC-20: `UploadE2EIT` covers all six types, `200` re-upload, `201` new id, `403` other publisher, `403` no role, `409` type conflict, `413` with and without `Content-Length`, `415`, `422` digest mismatch, `422` report, and byte-identical downloads.
- ✅ AC-21: `artifact.uploaded` with `publisher`, digest, type, size, outcome; `artifact.upload_rejected` with `code` and `publisher` once known; no bytes, tokens, query strings or ids in any log line (`logsNeitherBytesNorTokensNorTheQueryString`, server log of the E2E run).
- ✅ AC-22: `docs/operations.md` lists the final upload settings with defaults, the worst-case temporary space (256 MiB by default), that it must be outside the memory limit, and replaces the proposed "upload limits" line.

## Edge Cases
- ✅ EC-1: empty body → `201`, digest `e3b0c442…`; again → `200`.
- ✅ EC-2: `Expect: 100-continue` with a refused role, media type or announced size → final status without `100 Continue`; an accepted one gets `100 Continue`, then `201`.
- ✅ EC-3: two publishers upload under the same new id in parallel → one `201`, one `403`.
- ✅ EC-4: the same bytes under the same id twice in parallel → both `200`/`201`, one blob.
- ✅ EC-5: same bytes as `application/json; charset=utf-8`, then `application/json` → `409 CONFLICTING_DIGEST`.
- ✅ EC-6: `id=urn:example:a+b%252Fc` → held as `urn:example:a+b%2Fc` (`+` stays, `%25` decoded once); a non-ASCII id → `400`.
- ✅ EC-7: `multipart/form-data` → `415 UNSUPPORTED_MEDIA_TYPE`.
- ✅ EC-8: a schema bundle containing HTML → stored as uploaded, served with `Content-Security-Policy: sandbox; default-src 'none'`.
- ✅ EC-9: only `sha-512` → treated as no expected digest.
- ✅ EC-10: temporary directory unusable (a file instead of a directory) → `503 TEMPORARY_STORAGE_UNAVAILABLE` with `Retry-After`, `upload.temporary_storage_failed` at error level, nothing stored. A full disk takes the same path (any write error of the temporary file that is not a read error of the request); not simulated with a real full disk.
- ✅ EC-11: an allowlist entry with parameters → usage error, exit code `2`.

## Bugs
- None open. Found and fixed during the build: Jetty handed the request's `Content-Type` to the application in its own spelling for well-known values (case-insensitive header cache), so `application/JSON; charset=utf-8` would have been stored as `application/json; charset=utf-8`. The header cache is now case-sensitive.

## Observations (not bugs of this feature)
- The byte endpoint of PROJ-4 serves the recorded media type through the servlet response, which writes Jetty's spelling (`application/json;charset=utf-8` for `application/JSON; charset=utf-8`). The stored value and the metadata are exact; only that response header is normalised. This spec does not cover it; a fix would need a change of PROJ-4's response handling.
- A publisher can keep an upload slot by sending one byte just under every 30 seconds. The spec bounds idle time, not total time; rate limiting and quotas are the gateway's (Out of Scope). Unauthenticated callers never take a slot (the token is checked first).

## Security
- Authentication and role are checked before anything else; unauthenticated callers learn nothing about parameters or limits and never take an upload slot. Ownership is enforced by the store in one transaction (EC-3).
- No user input is echoed in problem details (only fixed texts, the type name from the closed list and the configured limit).
- Logs: `publisher` is quoted and escaped (PROJ-5); no bytes, tokens, query strings or ids (checked in tests and in the E2E server log).
- Active content is refused whatever the configuration; stored bytes are never unpacked or rendered and are served with the sandbox headers of PROJ-4.
- No key material committed: the gateway keys and tokens of the tests are generated at test time (`TestGateway`).

## Automated Tests
- Unit/integration: `UploadRoutesTest` (34), `UploadServeTest` (6), `ContentDigestHeaderTest` (35), `UploadSettingsTest` (5), `LimitedUploadTest` (4), `OpenApiDocumentTest` (extended).
- E2E: `UploadE2EIT` (8), `ContainersE2EIT.fourParallel64MiBUploadsStayInsideTheMemoryLimit` (CI only).

## Screenshots
None: the feature adds an API endpoint and no page.
