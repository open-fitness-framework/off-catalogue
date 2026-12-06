# PROJ-7: Report Ingest

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-4 (artifact store: reports stored as bytes in PostgreSQL, the byte and metadata endpoints)
- PROJ-5 (gateway authentication, publisher role and provenance; the JWKS fetcher with the network controls of Section 13 and `OFC_FETCH_ALLOWED_HOSTS`)

## User Stories
- As a report issuer (e.g. an OFE pipeline) I want to publish my signed reports to the catalogue so that evaluators and agents can find and retrieve them.
- As an evaluator or agent I want only reports whose signature verifies with a key the issuer publishes so that the catalogue holds no forged or garbled reports, without the catalogue deciding which reports to trust.
- As a relay publisher I want to publish reports of issuers other than myself so that reports reach the catalogue even when the issuer doesn't publish them itself.
- As an evaluator I want to see when an issuer has signed two different reports under the same report id so that I can quarantine both, as OFF §10.2 requires.

## Out of Scope
- Evaluation checks: validity period and expiry, assessment freshness, timestamp order, trust policies, allowed definitions
- Requiring the method, configuration or definitions a report pins to be held in the catalogue
- Checking or fetching evidence; evidence `href`s are stored as signed
- Search indexes over report payloads (PROJ-8); the issuer directory (PROJ-9)
- Key discovery other than the issuer URI (no `/.well-known/jwks.json` fallback, no DID resolution, no key from the report or header)
- Credential status and revocation (extension E4) beyond what off-core decides
- Several reports, or a report and its evidence, in one request
- Re-checking stored reports later (e.g. after an issuer removes a key)
- Deciding which variant of an equivocation is right; withdrawal and legal deletion (PROJ-12)

## Acceptance Criteria

**Ingest**
- [ ] AC-1: Given a publisher's token (PROJ-5) and `POST /v1/reports` with `Content-Type: application/vc+jwt` and a body of at most 1 MiB that off-core's `ReportVerifier` accepts with the issuer's key (AC-8), when the bytes are new, then they are stored exactly as received as artifact type `report` under the credential's `id`, with media type `application/vc+jwt`, and the answer is `201` with `Location: /v1/artifacts/sha256/<hex>` and the digest's metadata JSON (PROJ-4 AC-21, PROJ-5 AC-20) including a `report` object with `id`, `issuer`, `kid` and `equivocation` (AC-13).
- [ ] AC-2: Given the same bytes are already stored, when they are ingested again, then the answer is `200` with the same `Location` and body, nothing is written, and no JWKS is fetched.
- [ ] AC-3: Given a report from the same issuer with the same `id` whose payload is equal after JCS but whose bytes differ (re-signed), then it is stored as a new digest under the same `id` with `201`, and neither variant is an equivocation.
- [ ] AC-4: Given off-core's `ReportVerifier` refuses the JWS or the credential (e.g. `MALFORMED_JWS`, `INVALID_HEADER`, `UNSUPPORTED_ALGORITHM`, a structure violation, `INVALID_SIGNATURE`), then the answer is `422` with off-core's violations passed through unchanged (`code`, JSON Pointer `pointer`, `message`), and nothing is stored.
- [ ] AC-5: Given a `Content-Type` other than `application/vc+jwt` (compared case-insensitively, no parameters) or a `Content-Encoding` other than `identity`, then the answer is `415`; given `Content-Length` above 1 MiB, then `413` before the body is read, and a body without `Content-Length` is refused with `413` as soon as it passes 1 MiB; a `Content-Digest` is handled as in PROJ-16 AC-4. In each case nothing is stored.
- [ ] AC-6: Given no gateway, an invalid or missing token, an unavailable gateway JWKS, or a token without the publisher role, then the answer is as in PROJ-16 AC-6 (`503`, `401`, `503` with `Retry-After`, `403`) without reading the body. Any publisher may ingest a report of any issuer; report ids have no owner (PROJ-5 AC-17).
- [ ] AC-7: Given a credential `id` longer than 2048 characters, then `422`; given the `id` already holds artifacts of another type (PROJ-5 AC-18), or the digest is already held with another type (PROJ-4 AC-7), then `409`. Nothing is stored.

**Issuer key**
- [ ] AC-8: Given a report, then its key is looked up by fetching the credential's `issuer` URI: a `200` answer with media type `application/jwk-set+json` or `application/json` that is a JWKS, in which the key whose `kid` equals the JWS `kid` exactly and is an EC P-256 public key is used. Nothing else is tried: no other URL, and never a key from the report or its header.
- [ ] AC-9: Given the issuer's JWKS has no key with that `kid` (also after the refetch of AC-10), then the answer is `422` with off-core's `UNKNOWN_KEY`, and nothing is stored.
- [ ] AC-10: Given a fetched JWKS, then it is cached per issuer for 10 minutes, for at most 1,000 issuers (the least recently used one is dropped); a `kid` that is not in the cached JWKS causes one refetch; an issuer is fetched at most once every 30 seconds, and within that time the last result applies.
- [ ] AC-11: Given the issuer URI answers `404` or `410`, is not a JWKS (other media type, not a JSON object with a `keys` array, two keys with the same `kid`, private key members), is larger than the size limit, exceeds the redirect limit, or resolves to an address the controls of PROJ-5 AC-10 block (HTTPS only for issuers; private addresses only for hosts on `OFC_FETCH_ALLOWED_HOSTS`), then the answer is `422` with a problem code saying the issuer publishes no usable JWKS, and nothing is stored.
- [ ] AC-12: Given the fetch times out, the connection fails, or the issuer answers `5xx` or `429`, then the answer is `503` with `Retry-After` and a problem code, `jwks.fetch_failed` is logged with the scheme, host and path of the issuer URI and the cause, and nothing is stored.

**Equivocation**
- [ ] AC-13: Given the OFC holds a report with the same `issuer` and `id` whose payload differs from the new one after JCS, then the new report is stored (`201`), and from then on every variant of that `issuer` and `id` has `equivocation: true` in its `report` object, in the ingest response and in the metadata; `report.equivocation` is logged with the scheme, host and path of the issuer and the digests of the variants. Otherwise `equivocation` is `false`.
- [ ] AC-14: Given two different variants of the same `issuer` and `id` are ingested at the same time, then both are stored and both have `equivocation: true`.
- [ ] AC-15: Given two reports with the same `id` from different issuers, then both are stored under that `id` and neither is an equivocation.

**Metadata**
- [ ] AC-16: Given a stored report, then its metadata (`GET /v1/artifacts/sha256/{hex}`) has the `report` object with `id`, `issuer`, `kid` and `equivocation`; the metadata of other artifact types has no `report` object.

**Configuration, contract, performance and logs**
- [ ] AC-17: Given `OFC_FETCH_CA_FILE`, then the PEM certificates in it are trusted for JWKS fetches in addition to the JDK's; a file that cannot be read, contains no certificate or contains private key material makes `ofc serve` exit with code `2`.
- [ ] AC-18: Given `openapi.yaml`, then it describes `POST /v1/reports` with the bearer security scheme, the request body, every response, every problem code of this feature and the `report` object in the metadata, and the E2E tests validate every response against it.
- [ ] AC-19: Given at least 100,000 stored reports in embedded PostgreSQL, then the query plan of every lookup this feature adds (e.g. the reports of one `issuer` and `id`) uses an index and no sequential scan.
- [ ] AC-20: Given the issuer's JWKS is cached and holds the `kid`, when a report is ingested, then no network request is made for it.
- [ ] AC-21: Given the E2E tests in the test environment, with an ES256 issuer key and a test CA generated at test time (no private key committed) and the issuer's JWKS served over HTTPS from a host on `OFC_FETCH_ALLOWED_HOSTS`, then they cover: a report from an issuer the OFC has never seen (`201`), an identical re-ingest (`200`), a re-signed report (`201`, no equivocation), a forged report signed by another key under the same `kid` (`422 INVALID_SIGNATURE`), an unknown `kid` (`422 UNKNOWN_KEY`), an issuer URI answering `404` (`422`), an unreachable issuer (`503`), an equivocation (both variants flagged), and a byte-identical download of every stored report.
- [ ] AC-22: Given an ingest, then its outcome is logged: `report.ingested` with `publisher`, digest, the issuer's scheme, host and path and whether it was stored or unchanged; or `report.rejected` with `publisher` (when known) and the problem or violation codes. No log line contains the JWS, the payload, a token or a query string.
- [ ] AC-23: Given `docs/operations.md`, then it lists `OFC_FETCH_CA_FILE` and the issuer JWKS cache limits, and states that the OFC needs outgoing HTTPS to issuer hosts.

## Edge Cases
- EC-1: A body with a trailing line break → `422` (off-core `MALFORMED_JWS`); the OFC never trims or changes the bytes.
- EC-2: A report signed with RS256 → `422 UNSUPPORTED_ALGORITHM`, and no JWKS is fetched.
- EC-3: The issuer rotates its keys → the new `kid` triggers a refetch; reports stored earlier stay stored even if their key later disappears from the JWKS (the signature is checked once, at ingest).
- EC-4: The issuer URI redirects (e.g. to `/jwks.json`) → followed within the redirect limit, each hop checked; the issuer identity stays the credential's `issuer`.
- EC-5: Many reports of one issuer with random `kid`s → at most one fetch every 30 seconds for that issuer; all of them `422 UNKNOWN_KEY`.
- EC-6: An issuer URI on `localhost`, a private address or an IP literal of one → `422` unless its host is on `OFC_FETCH_ALLOWED_HOSTS`.
- EC-7: A report whose evidence `href`s point at this OFC for digests it doesn't hold → stored (no evidence checks).
- EC-8: A third variant of an equivocated `issuer` and `id` that is JCS-equal to one of the earlier ones → stored, and flagged like all variants of that `issuer` and `id`.
- EC-9: More than 1,000 issuers → the least recently used issuer's JWKS is dropped and fetched again on its next ingest.
- EC-10: The issuer answers with a JWKS that also contains RSA or other keys → they are ignored; only an EC P-256 key with the exact `kid` is used.

## Technical Requirements (optional)
- off-core 0.1.0 (released, from Maven Central) does the JWS, structure and signature checks: `ReportVerifier.verify` with a `KeyLookup` that the OFC implements on top of the issuer JWKS cache; JCS for the equivocation comparison also comes from off-core.
- The JWKS fetcher of PROJ-5 is reused, with HTTPS only for issuer URIs (the plain-HTTP exception is for the gateway JWKS only).
- The report bytes, its `issuer`, `id` and `kid` and the equivocation flag are written in one transaction (`docs/stack.md`); PROJ-8 adds its indexes to the same ingest later.
- The cache keeps only the parsed public keys, so its memory stays small.
- E2E keys and the test CA are generated at test time; how the test serves the issuer's JWKS over HTTPS to the OFC container is the factory's choice.

## Open Questions
- [ ] _none_

## Product Decisions
- The OFC checks exactly what off-core's `ReportVerifier` checks, with the issuer's published key; nothing that belongs to an evaluator (validity period, freshness, timestamp order, pinned inputs), because old and expired reports stay valuable for reproducing decisions and the catalogue is no trust authority (2026-12-06).
- OFF 0.3 defines no key discovery for repositories (evaluators pin keys in trust policies). The OFC fetches the issuer URI as a JWKS and uses the key with the exact `kid`, the convention the off-engine follows; no fallback, because a host-wide well-known JWKS may belong to another issuer on the same host. Proposed to the specification in open-fitness-framework/off-specification#36 (2026-12-06).
- Issuer JWKS cached for 10 minutes per issuer, at most 1,000 issuers, one refetch for an unknown `kid`, at most one fetch per issuer every 30 seconds. No key or no usable JWKS is `422` (not retryable); only transient failures are `503` with `Retry-After`, as the PRD requires (2026-12-06).
- `POST /v1/reports` with the raw JWS, stored under the credential `id` as `application/vc+jwt`; `201` for a new digest (including a re-signed report), `200` for an identical re-ingest, off-core's violations passed through as `422` (2026-12-06).
- No evidence checks: evidence may be hosted elsewhere or be private under core `summary` access, and the content-addressed store already guarantees that held evidence matches its digest. The feature map no longer lists "evidence digests" for PROJ-7, and PROJ-7 does not depend on PROJ-16 (2026-12-06).
- Equivocation (same issuer and `id`, payloads that differ after JCS) keeps every variant and flags all of them publicly with `equivocation: true`: a fact OFF §10.2 names, which evaluators need to quarantine both, never a verdict on which variant is right (2026-12-06).
