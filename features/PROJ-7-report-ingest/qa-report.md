# QA Report: PROJ-7 Report Ingest (#29)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** the head of `factory/29` (see the PR)

## Result
**Production-ready:** Yes
- Acceptance criteria: 23 of 23 passed (AC-21 locally against the runnable JAR; in the container test environment it runs in the PR's CI)
- Edge cases: 10 of 10 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one robustness gap found and fixed during QA, see Security)

## Acceptance Criteria
- ✅ AC-1: a new report is stored exactly as received as `report` under the credential `id` with `application/vc+jwt`; `201`, `Location: /v1/artifacts/sha256/<hex>`, metadata JSON with `publisherLabel` and the `report` object (`ReportIngestTest.storesANewReportExactlyAsReceivedUnderItsId`, `ReportRoutesTest.storesANewReport…`, `ReportIngestE2EIT`).
- ✅ AC-2: identical bytes again → `200`, same `Location` and body, no new rows, no JWKS fetch, also from another publisher (`ReportIngestTest.anIdenticalReingest…`, `ReportRoutesTest`, E2E).
- ✅ AC-3: a re-signed report (same payload after JCS, other bytes) → new digest, `201`, neither variant flagged (`ReportIngestTest.aResignedReport…`, E2E).
- ✅ AC-4: off-core violations passed through unchanged as `422 REPORT_REJECTED` with `violations` (`code`, `pointer`, `message`): `MALFORMED_JWS`, `UNSUPPORTED_ALGORITHM`, `UNKNOWN_MEMBER` with pointer `/unexpected`, `INVALID_SIGNATURE`; nothing stored.
- ✅ AC-5: `Content-Type` with parameters or another type → `415 UNSUPPORTED_MEDIA_TYPE` (case-insensitive `Application/VC+JWT` accepted); `Content-Encoding: gzip` → `415`; `Content-Length` over 1 MiB → `413` before reading; a chunked body without `Content-Length` → `413` once it passes 1 MiB; exactly 1 MiB passes the size check; `Content-Digest` mismatch → `422 DIGEST_MISMATCH`, malformed → `400 INVALID_CONTENT_DIGEST`.
- ✅ AC-6: no token → `401`, token without role → `403` (before the media type is checked), no gateway → `503 GATEWAY_NOT_CONFIGURED`; no JWKS fetch in these cases. A relay publisher may ingest any issuer's report.
- ✅ AC-7: an `id` over 2048 characters → `422 REPORT_ID_NOT_ACCEPTED`; an id held as `profile` → `409 CONFLICTING_ID_TYPE`; the bytes held as `profile` → `409 CONFLICTING_DIGEST`; nothing stored.
- ✅ AC-8: the key comes from the issuer URI fetched over HTTPS as `application/jwk-set+json` or `application/json`; only the EC P-256 key with the exact `kid` (case-sensitive) is used; plain HTTP is refused even for allowlisted hosts; a `text/html` answer is refused (`TrustedCertificatesTest`, `IssuerKeysTest`).
- ✅ AC-9: a `kid` missing from the JWKS (also after the refetch) → `422` with off-core's `UNKNOWN_KEY`.
- ✅ AC-10: cached 10 minutes; one refetch for an unknown `kid`; at most one fetch per issuer every 30 seconds with the last result applying; 1,000 issuers with LRU eviction; concurrent lookups of one issuer share one fetch (`IssuerKeysTest`, hand-moved clock).
- ✅ AC-11: `404`, `410`, other media type, not an object with `keys`, two keys with the same `kid`, private key members, too large, too many redirects, blocked addresses → `422 ISSUER_JWKS_UNUSABLE` (core tests on the fetcher and the cache, route test, E2E `404`).
- ✅ AC-12: time limit, connection failure, `5xx`, `429` → `503 ISSUER_JWKS_UNAVAILABLE` with `Retry-After`; `jwks.fetch_failed` logged with scheme, host and path (no query) and the cause (`SafeFetcherTest.tellsTemporaryFromPermanentFailures`, `IssuerKeysTest`, E2E unreachable issuer).
- ✅ AC-13: a second payload under the same issuer and `id` → stored (`201`), both variants `equivocation: true` in the response and the metadata; `report.equivocation` logged with the issuer and the variant digests.
- ✅ AC-14: two variants ingested at the same time (barrier-started threads) → both stored, both flagged, `report.equivocation` logged exactly once.
- ✅ AC-15: the same `id` from two issuers → both stored under the `id`, neither flagged.
- ✅ AC-16: `GET /v1/artifacts/sha256/{hex}` of a report has the `report` object; a profile's metadata has none.
- ✅ AC-17: `OFC_FETCH_CA_FILE` trusted in addition to the JDK's store (HTTPS fetch with a certificate made by `keytool` at test time works only with the file); missing file, no certificate, unreadable certificate, private key block → `ofc serve` exit code `2`.
- ✅ AC-18: `openapi.yaml` describes `POST /v1/reports` with the bearer scheme, request body, every response and problem code, `ReportMetadata`/`ReportObject`/`Violation`; route and E2E tests validate every response against it; `OpenApiDocumentTest` checks it is valid OpenAPI 3.1 and lists every problem code.
- ✅ AC-19: `ReportQueriesExplainTest` on 100,000 reports: report object by digest (`report_pkey` + `report_variants`), other-payload check and variants list (`report_variants`, no sort), re-ingest lookup (`artifact_pkey`); no sequential scan.
- ✅ AC-20: a cached JWKS holding the `kid` → no fetch (`IssuerKeysTest.findsTheEcKeyWithTheExactKidAndCachesIt` counts fetches).
- ✅ AC-21: `ReportIngestE2EIT` covers never-seen issuer (`201`), identical re-ingest (`200`), re-signed (`201`, no equivocation), forged (`422 INVALID_SIGNATURE`), unknown `kid` (`422 UNKNOWN_KEY`), issuer `404` (`422`), unreachable issuer (`503`), equivocation (both flagged) and a byte-identical download of every stored report. ES256 keys and the test CA are generated at test time (`TestReports`, `deploy/test-tls.sh`); the JWKS is served over HTTPS from a host on `OFC_FETCH_ALLOWED_HOSTS`. Ran green locally against the runnable JAR; in the container environment it runs in the PR's `delivery` check.
- ✅ AC-22: `report.ingested` with `digest`, `issuer` (scheme, host, path), `outcome` (`stored`/`unchanged`) and `publisher`; `report.rejected` with `code`, violation codes and `publisher` when known; no JWS, payload, token or query string in any line (asserted in `ReportRoutesTest`).
- ✅ AC-23: `docs/operations.md` lists `OFC_FETCH_CA_FILE`, the issuer cache limits and the outgoing HTTPS requirement to issuer hosts.

## Edge Cases
- ✅ EC-1: a trailing line break → `422 MALFORMED_JWS`; bytes never trimmed.
- ✅ EC-2: an RS256 report → `422 UNSUPPORTED_ALGORITHM`, zero fetches.
- ✅ EC-3: a new `kid` after rotation triggers the refetch and is found; stored reports are never checked again.
- ✅ EC-4: redirects are followed by the PROJ-5 fetcher (at most 3, each hop checked); the stored issuer is the credential's `issuer`.
- ✅ EC-5: 20 random `kid`s within 30 seconds → one fetch, all `UNKNOWN_KEY`.
- ✅ EC-6: an issuer resolving to a private address off the allowlist → refused before any connection (permanent → `422`).
- ✅ EC-7: evidence `href`s are not looked at (the test reports point to hosts the OFC never fetches).
- ✅ EC-8: a third variant JCS-equal to the first → stored and flagged like all variants.
- ✅ EC-9: the least recently used issuer is dropped and fetched again on its next ingest (tested with a limit of 3).
- ✅ EC-10: RSA and Ed25519 keys in the JWKS are ignored; only the P-256 key with the exact `kid` is used.

## Bugs
None open.

## Security
- **SSRF:** issuer URIs go through the PROJ-5 fetcher: HTTPS only (also for allowlisted hosts), every resolved address checked, connection to the checked address, redirect/size/time limits. Only publishers (gateway token with role) reach the fetch.
- **Fetch amplification:** at most one fetch per issuer every 30 seconds; the last result, including a failure, applies in between. Concurrent requests for one issuer wait for the one fetch.
- **Memory (found and fixed during QA):** the cache is keyed by the issuer string; 1,000 issuers of up to 1 MiB each could have held about 1 GiB. Issuer URIs longer than 2048 characters are now refused (`422 ISSUER_JWKS_UNUSABLE`) without being fetched or cached (`IssuerKeysTest.anOverlongIssuerIsNeitherFetchedNorCached`).
- **No trust statements:** the API, logs and OpenAPI texts state facts only (`equivocation`, violations); nothing says "valid", "verified" or "trusted".
- **Secrets:** no key material is committed; test keys, the test CA and its TLS key are generated at test time; the CA's own key is deleted after signing. `OFC_FETCH_CA_FILE` refuses files with private key material.
- **Logs:** violation codes only, issuer without query string or user information, no JWS or payload.

## Automated Tests
- Unit/integration (`./mvnw -B verify`, embedded PostgreSQL): `IssuerKeysTest` (12), `ReportIngestTest` (15), `ReportQueriesExplainTest` (4), `TrustedCertificatesTest` (4), `SafeFetcherTest` (+1), `JwkSetTest` (+1), `ReportRoutesTest` (9), `GatewayServeTest` (+2), `OpenApiDocumentTest`, `OfcTest` (migration count). Coverage gates of both modules met.
- E2E: `ReportIngestE2EIT` (7) plus the existing `PublisherE2EIT` and `UploadE2EIT` green against the runnable JAR (`-Xmx160m`) with embedded PostgreSQL, the file blob store, the test gateway and the issuer HTTPS server with the CA of `deploy/test-tls.sh`. The container test environment runs in the PR's CI.

## Screenshots
None: the feature is an HTTP API without pages.
