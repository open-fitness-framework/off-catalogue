# QA Report: PROJ-5 Gateway Authentication, Publisher Provenance and Id Ownership (#19)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `0f706fe` (code), CI run of the pull request for the test environment

## Result
**Production-ready:** Yes
- Acceptance criteria: 30 of 30 passed · edge cases: 11 of 11 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## How it was tested
- `./mvnw -B verify` (enforcer, Spotless, Error Prone + NullAway, all unit and integration tests on embedded PostgreSQL 19, JaCoCo gates): green. Core 177 tests (line 96.5 %, branch 88.5 %), server 94 tests (line 95.8 %, branch 93.9 %).
- E2E suite (`off-catalogue-e2e`) run locally against the runnable `ofc.jar` with embedded PostgreSQL, the fake S3 server and the test gateway (keys generated at test time, JWKS on port 8099): 23 tests green, the two container tests skipped (no Docker daemon in the factory). The server log of that run contains no token (`eyJ…`) and the expected `gateway.*` events.
- Operator commands run from `ofc.jar` against the E2E database: `ownership reassign --from` (7 ids), the same again (`Nothing changed`), `publisher pseudonymise` (26 records), the same again (`Nothing changed`), `--to erased:x` (exit `2`).
- Platform checks: `actionlint`, `hadolint`, `docker compose config` for `deploy/compose.test.yml`: green.

## Acceptance Criteria
- ✅ AC-1: all three settings → `gateway.configured issuer="…" jwks=http://localhost/jwks.json` (scheme, host, path; no port, no query); one or two of them → usage error naming the missing settings (`GatewayServeTest`).
- ✅ AC-2: none of them → starts, `gateway.not_configured`, `GET /v1/publisher` `503 GATEWAY_NOT_CONFIGURED` (no `Retry-After`), `/livez`, `/readyz` and the artifact endpoints unchanged (`GatewayServeTest`, `PublisherRoutesTest`).
- ✅ AC-3: relative URL, `ftp`, `http` for a host not on the allowlist, user information, unparsable URL → usage error (exit `2`) (`GatewayServeTest`, `FetchPolicyTest`).
- ✅ AC-4: ES256 and RS256 accepted; `none`, `HS256`, `ES384`, missing/empty `kid`, unknown `kid`, `crit`/`jku`/`jwk`/`x5u`/`x5c`, bad signatures, wrong `iss`, wrong `aud` (string and array), `exp` missing/non-numeric/past beyond 60 s, `nbf` beyond 60 s, `sub` empty/too long/`erased:`/non-string refused; `aud` arrays containing the audience and other header members accepted (`TokenVerifierTest`).
- ✅ AC-5: every refusal is `401 AUTHENTICATION_FAILED` with `WWW-Authenticate: Bearer` and the same detail; `gateway.token_rejected check=<name>` logged, never the token (`PublisherRoutesTest`, E2E log).
- ✅ AC-6: only the named claims are read; other claims (`email`, `name` when not the label claim) never appear in logs; the token check logs no claim value, and the `sub` appears only as `publisher` in store events.
- ✅ AC-7: role as string or array member → publisher; other strings, arrays without it, non-strings, missing claim → not a publisher (`TokenVerifierTest`).
- ✅ AC-8: background fetch at start without blocking it (`JwksCacheTest`, `GatewayServeTest.startsWhileTheGatewayIsUnreachable`); refresh every 5 minutes; unknown `kid` → one refetch, at most one per 30 s (`JwksCacheTest`, `PublisherRoutesTest.aKeyRotationTriggersOneRefetch`).
- ✅ AC-9: failed refetch → last copy used while younger than the max age, `gateway.jwks_fetch_failed url=… cause=…`; older or none → `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`, `/readyz` still `200` (`JwksCacheTest`, `PublisherRoutesTest`).
- ✅ AC-10: https, or http only for allowlisted hosts; every resolved address checked (also the second of two); loopback, private, link-local, unique-local, unspecified, multicast refused unless allowlisted; the socket goes to the checked address (resolved once per request); 3 redirects followed, the 4th refused, each redirect checked; size limit (Content-Length, chunked, unframed) and time limit (also slow drips and a slow resolver) enforced (`SafeFetcherTest`, `FetchPolicyTest`).
- ✅ AC-11: only P-256 and RSA ≥ 2048 keys used (small RSA, P-384, OKP, off-curve points, `use: enc`, mismatching `alg`, `key_ops` without `verify` skipped); non-object, missing `keys`, duplicate members, trailing data and private members (`d`, `p`, `k`, …) refuse the whole document, logged as `gateway.jwks_refused` (`JwkSetTest`, `JwksCacheTest`).
- ✅ AC-12: `200` with `sub`, `publisher` and `label` only when present, `Cache-Control: no-store`; a valid token without the role gets `200` with `publisher: false` (`PublisherRoutesTest`, E2E).
- ✅ AC-13: label from the configured claim (1–128 characters, no control characters); not configured or missing → no label, no log; empty, too long, control characters, non-string → no label, `gateway.label_invalid claim=<name>` without the value, request goes on (`TokenVerifierTest`).
- ✅ AC-14: first publisher's `sub` becomes the owner in the same transaction (`OwnershipAndProvenanceTest`).
- ✅ AC-15: another publisher refused (`ID_OWNED_BY_ANOTHER_PUBLISHER`) for a new digest, an existing digest and the exact pair already held; row counts unchanged; for blob types no blob written; the owner may add digests.
- ✅ AC-16: 8 parallel first stores of different publishers under one new id: exactly one stored, seven refused, one owner, one artifact row.
- ✅ AC-17: report ids have no owner and accept any publisher; evidence has no id and no `held_id` row.
- ✅ AC-18: another type under a held id refused (`CONFLICTING_ID_TYPE`) for the owner, another publisher, report and non-report ids, new bytes and bytes held elsewhere; nothing changes.
- ✅ AC-19: provenance (`sub`, label, time) for a new digest and for a new pair only; a repeated store records nothing.
- ✅ AC-20: `publisherLabel` in the metadata (label of the first store of the digest) and per ref (label of the pair); left out without a label; checked against `openapi.yaml` (`ArtifactRoutesTest`, E2E).
- ✅ AC-21: no public response contains the `sub` (`ArtifactRoutesTest`, E2E `publicResponsesShowTheLabelButNeverTheSub`); only `/v1/publisher` returns the caller's own.
- ✅ AC-22: `artifact.stored`, `artifact.id_added`, `artifact.store_refused` and `blob.exists` carry `publisher="<sub>"` (quotes and backslashes escaped).
- ✅ AC-23: `--id` and `--from` reassign, print `Ids changed: <n>`, log `ownership.reassigned`, exit `0`; new owner may store, previous owner refused (`OwnershipAdminTest`, `OperatorCommandsTest`).
- ✅ AC-24: neither/both of `--id`/`--from`, empty `--to`, `erased:` prefix, unknown id, report id → stderr reason, exit `2`, nothing changed.
- ✅ AC-25: every occurrence replaced by one `erased:<uuid>`, labels removed, pseudonym and counts printed and logged, erased `sub` not in the log; afterwards the `sub` owns none of the ids and the labels are gone from public responses.
- ✅ AC-26: commands need only the database options, run from the runnable JAR like `ofc migrate`; a failing statement (trigger) rolls back the whole pseudonymisation.
- ✅ AC-27: `openapi.yaml` describes `GET /v1/publisher` with the `gatewayToken` bearer scheme (only there), `200`/`401`/`500`/`503`, the three new problem codes and `publisherLabel`; valid OpenAPI 3.1; every server and E2E response validated against it.
- ✅ AC-28: `EXPLAIN` on 100,000 artifacts: owner of an id (`held_id_pkey`), ids owned by a `sub` (`held_id_by_owner`), provenance of a `sub` (`artifact_provenance_by_sub`, `artifact_id_provenance_by_sub`), label of a digest and the versions join (`artifact_id_provenance_pkey`): no sequential scan (`ArtifactQueriesExplainTest`, `OwnershipQueriesExplainTest`).
- ✅ AC-29: E2E `PublisherE2EIT` with ES256 and RS256 keys generated at test time: valid tokens with/without role and with/without label `200`; expired, wrong issuer, wrong audience, unknown `kid`, `alg` `none` `401`. Locally green; the CI test environment run is in the pull request checks.
- ✅ AC-30: `docs/operations.md` lists the final configuration names, the GDPR decision (row "Erasure requests for publisher provenance"), the runbooks "Ownership reassignment" and "Erasure of publisher provenance" and the gateway requirements.

## Edge Cases
- ✅ EC-1: token in the query string (with and without a header), in a cookie, `Basic` scheme, two `Authorization` headers → `401`.
- ✅ EC-2: an 8,200-character `Authorization` header → `401` (`check=too_long`) or `431` from Jetty's header limit.
- ✅ EC-3: `Ålice` and `ålice` are different owners; a non-ASCII `sub` is returned exactly.
- ✅ EC-4: rotated keys: the new `kid` triggers one refetch and is accepted at once; the old `kid` works while it is in the JWKS.
- ✅ EC-5: 20 random `kid`s → one refetch, all `401`; the next refetch only after 30 s.
- ✅ EC-6: allowlisted gateway redirecting to a host with a private address → refused (`address refused`), counts as a failed fetch.
- ✅ EC-7: a changed label applies to new publications; earlier ones keep theirs.
- ✅ EC-8: ids without owner (the V3 backfill) refuse every store until `ofc ownership reassign --id` assigns one.
- ✅ EC-9: a pseudonymised `sub` that comes back owns nothing and can claim new ids.
- ✅ EC-10: pseudonymising an unknown `sub` and reassigning to the current owner change nothing, say so, exit `0`.
- ✅ EC-11: `--from` moves ids of several types; the type lock is unchanged.

## Bugs
None open. Found and fixed during the build: the first CI run of the pull request showed that the PROJ-4 container test `ContainersE2EIT` seeded a report and a profile under the same id, which the type lock (AC-18) now refuses as intended; the test now uses one id per type. In that run `PublisherE2EIT` was already green in the CI test environment, so the OFC container reaches the test gateway on the runner. Also: the on-demand refetch after a failed start used the same 30-second budget as the unknown-`kid` refetch, so a key rotation right after the first request waited 30 seconds; the two triggers now have separate limits (`PublisherRoutesTest.aKeyRotationTriggersOneRefetch`).

## Security
- Algorithm confusion: keys are looked up by `kid` and algorithm; an RS256 signature presented as ES256 fails; `none`/`HS*` refused before any key lookup.
- No token, request body, key material or URL query string in logs or problem details (the JWKS URL is logged as scheme, host and path; checked with a URL that has a query).
- SSRF: the fetcher refuses private and special addresses for hosts not on the allowlist, checks every redirect and connects only to the address it checked (no second DNS lookup).
- SQL: all statements are parameterised.
- The `sub` (personal data) never appears in public responses or in `toString()` of `Publisher`/`Caller`.
- `sub` values with NUL or unpaired surrogates are refused at the token check instead of causing a database error.

## Automated Tests
- Unit/integration (core): `OwnershipAndProvenanceTest`, `OwnershipAdminTest`, `PublisherTest`, `OwnershipQueriesExplainTest`, `ArtifactQueriesExplainTest` (extended), `SafeFetcherTest`, `FetchPolicyTest`, `JwkSetTest`, `JwksCacheTest`, `ArchitectureTest` (`java.net` only in `fetch` and `store.s3`).
- Server: `TokenVerifierTest`, `PublisherRoutesTest`, `GatewayServeTest`, `OperatorCommandsTest`, `ArtifactRoutesTest` (labels), `OpenApiDocumentTest` (path list, bearer scheme).
- E2E: `PublisherE2EIT` (AC-29, AC-20, AC-21).

## Screenshots
None: this feature adds no page; `GET /v1/publisher` and the `publisherLabel` fields are JSON API changes.
