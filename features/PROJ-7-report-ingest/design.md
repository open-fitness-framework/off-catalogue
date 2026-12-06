# Design: PROJ-7 Report Ingest

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- fetch
|   +-- SafeFetcher             now also hands out the response's media type, and tells a temporary
|   |                           failure (timeout, connection, 5xx, 429) apart from a permanent one
|   +-- IssuerJwksFetcher       GET of an issuer URI: HTTPS only, media type check, safe description
|   +-- TrustedCertificates     OFC_FETCH_CA_FILE: extra PEM CA certificates next to the JDK's
+-- jwks/JwkSet                 optional strict mode: two keys with the same kid refuse the document
+-- ingest
|   +-- IssuerKeys              the issuer JWKS cache: 10 min, 1,000 issuers (LRU), one fetch per
|   |                           issuer every 30 s, only parsed P-256 keys in memory
|   +-- ReportIngest            the ingest: digest, re-ingest shortcut, off-core ReportVerifier with
|   |                           a KeyLookup on IssuerKeys, JCS digest of the payload, store + report row
|   +-- ReportRecords           the report table: write inside the store's transaction, equivocation,
|   |                           the report object of a digest
|   +-- ReportRefusedException  why a report is refused (violations, no usable JWKS, JWKS unreachable,
|                               id not storable)
+-- store/ArtifactStore         optional hook that runs inside the write transaction
+-- db/migration V4             report table and its index

off-catalogue-server
+-- ReportRoutes                POST /v1/reports: order of checks, answer, logs
+-- ArtifactRoutes              `report` object in the metadata of report digests
+-- ProblemException/Problems   optional `violations` member of a problem
+-- cli/GatewayOptions          OFC_FETCH_CA_FILE, one fetcher for gateway and issuer JWKS
+-- openapi.yaml                POST /v1/reports, the new problem codes, the `report` object

off-catalogue-e2e
+-- TestIssuer                  ES256 issuer keys generated at test time, JWKS served over HTTPS
+-- ReportIngestE2EIT           every case of AC-21 against the built image
deploy/test-tls.sh              throwaway CA and TLS key of the test issuer host (keytool)
deploy/compose.test.yml         one-off step `test-tls` running it when the environment starts;
                                OFC_FETCH_CA_FILE for the OFC
```

## B) Data Model

**Report** (new, one row per stored report digest):
- digest (key; the artifact row of PROJ-4 holds the bytes)
- report id (the credential `id`; also the artifact id) and issuer (the credential `issuer`), exact strings
- `kid` of the protected header
- series key: SHA-256 of issuer and id together (fixed length, so that long issuers and ids never break an index)
- payload digest: SHA-256 of the payload after JCS (RFC 8785)
- ingested at

Equivocation is not stored as a flag: a report is an equivocation when another report of the same series has a different payload digest. It is computed when the metadata is read, from one index on (series key, payload digest). So a third variant (EC-8) and all earlier ones are flagged at once, and a re-signed report (same payload digest) is not (AC-3).

Index: report by series key and payload digest (variants of one issuer and id; equivocation check). The digest key serves the metadata lookup. `EXPLAIN` tests on 100,000 reports for each lookup.

Stored in: PostgreSQL (existing database `db`), in the same transaction as the artifact, id and provenance rows.

In memory: the issuer JWKS cache (at most 1,000 issuers, only `kid` → P-256 public key).

## C) Technical Decisions

- **Order of the checks.** Before the body is read: gateway token and publisher role (as PROJ-16), `Content-Encoding` (`415`), `Content-Type` exactly `application/vc+jwt` case-insensitively without parameters (`415 UNSUPPORTED_MEDIA_TYPE`), `Content-Length` over 1 MiB (`413 UPLOAD_TOO_LARGE`), `Content-Digest` (`400`). Then the body is read through the counting stream of PROJ-16 (stops at 1 MiB + 1 byte), the digest is computed and compared with `Content-Digest` (`422 DIGEST_MISMATCH`).
- **Re-ingest shortcut (AC-2).** If the digest is already held as a report, the answer is `200` with its metadata at once: nothing is verified again, nothing written, no JWKS fetched. Held with another type → `409 CONFLICTING_DIGEST`.
- **Verification is off-core's.** `ReportVerifier.verify` with a key lookup that asks the issuer cache and remembers what happened. Afterwards:
  - valid → store;
  - the only violation is off-core's `UNKNOWN_KEY` and the issuer cache could not get a usable JWKS → `422 ISSUER_JWKS_UNUSABLE` (permanent) or `503 ISSUER_JWKS_UNAVAILABLE` with `Retry-After` (temporary);
  - otherwise → `422 REPORT_REJECTED` with off-core's violations unchanged (`code`, `pointer`, `message`), including `UNKNOWN_KEY` when the JWKS has no such `kid`. Payload violations win over a failed fetch (assumption 1 of the check).
- **Issuer key lookup.** The issuer URI is fetched with the PROJ-5 fetcher, HTTPS only (plain HTTP never, also not for allowlisted hosts), at most 3 redirects, each hop checked (EC-4), the size and time limits of `OFC_FETCH_MAX_BYTES` and `OFC_FETCH_TIMEOUT`. Accepted: `200` with media type `application/jwk-set+json` or `application/json` (parameters such as `charset` allowed), a JSON object with a `keys` array, no private key members, no two keys with the same `kid`. Only an EC P-256 key with exactly the JWS `kid` is used (EC-10); off-core's lookup is only asked for `ES256` (EC-2: other algorithms never reach it).
- **Permanent vs. temporary fetch failures.** Permanent (`422`): `404`, `410` and every other non-retryable status, wrong media type, not a JWKS, too large, too many redirects, a refused URL or address (not HTTPS, user info, private address of a host off the allowlist, EC-6). Temporary (`503`): time limit, connection failure, DNS failure, TLS handshake failure, a truncated response, `5xx`, `429` and `408`. `jwks.fetch_failed` is logged for each failed fetch with the issuer's scheme, host and path, the cause and whether it is temporary.
- **Cache (AC-10, AC-20).** Per issuer: the parsed keys with their fetch time, the time of the last fetch and its failure, if it failed. A lookup uses fresh keys (younger than 10 minutes) holding the `kid` without any network request. Otherwise it fetches, unless the issuer was fetched within the last 30 seconds: then the last result applies (its failure, or "unknown `kid`"). A failed refetch does not throw away fresh keys. Concurrent lookups of one issuer wait for one fetch; different issuers fetch in parallel. At most 1,000 issuers; the least recently used one is dropped (EC-9).
- **Equivocation (AC-13, AC-14).** Inside the store's transaction, after the artifact and id rows, the report row is written under a transaction-scoped PostgreSQL advisory lock on the series key. Two variants arriving at the same time are serialised: the second sees the first, both are stored, and from then on both read as `equivocation: true`. The ingest that creates the equivocation logs `report.equivocation` with the issuer's scheme, host and path and the digests of the variants (at most 100).
- **Id rules (AC-7).** A credential `id` longer than 2048 characters, or one the store does not accept as an artifact id, is `422 REPORT_ID_NOT_ACCEPTED`. The id held with another type → `409 CONFLICTING_ID_TYPE` (PROJ-5 type lock); report ids have no owner, so any publisher may ingest (AC-6).
- **Answer.** `201` for a new digest, `200` when nothing changed (also when an identical parallel ingest won the race); both with `Location: /v1/artifacts/sha256/<hex>`, `Cache-Control: no-store` and the metadata JSON, which now has the `report` object for report digests (AC-16).
- **`OFC_FETCH_CA_FILE` (AC-17).** PEM certificates trusted for all JWKS fetches in addition to the JDK's trust store. A file that cannot be read, has no certificate or contains private key material stops `ofc serve` with exit code `2`.
- **Logs (AC-22).** `report.ingested` with `publisher`, `digest`, `issuer` (scheme, host, path) and `outcome` (`stored`, `unchanged`); `report.rejected` with `publisher` (once the token is checked), `code` and, for `REPORT_REJECTED`, the off-core violation codes. Never the JWS, the payload, a token or a query string.
- **E2E (AC-21).** The test environment gets a one-off step that generates a throwaway CA and a TLS key and certificate for `host.docker.internal` with the JDK's `keytool` (from the OFC image) when it starts, into a directory outside the repository (`/tmp/ofc-test-tls` on the runner). The OFC trusts the CA through `OFC_FETCH_CA_FILE`; the tests on the runner serve the issuer JWKS over HTTPS with that TLS key and sign reports with ES256 keys they generate themselves.

## D) Dependencies

- `off-catalogue-core`: `org.open-fitness-framework:off-core` 0.1.0 (Maven Central; already pinned in the parent POM): `ReportVerifier`, `KeyLookup`, `P256PublicKey`, `OffJson`, `Jcs`. Nothing else new.

## E) Backend Needed?

Yes: the write endpoint, the JWKS fetching and the report table in PostgreSQL.

## F) Operations

- **New dependencies → health check:** none new; issuer JWKS endpoints are already documented as not checked (a failure fails only that ingest, with a retryable problem code).
- **New state → `state`:** none; one table in the existing database `db`. The issuer cache is memory only.
- **New secrets (names only):** none. `OFC_FETCH_CA_FILE` holds public CA certificates only.
- **Configuration:** `OFC_FETCH_CA_FILE` (optional); the issuer cache limits are fixed (10 minutes, 1,000 issuers, 30 seconds) and documented.
- **Pipeline:** `deploy/compose.test.yml` gets the `test-tls` step, the CA file for the OFC and the bind mount of the generated directory (outside the repository).
- **Feature flag:** none (the gateway settings switch the write layer on).

## Decision Log

- **Decision:** equivocation computed from the payload digests at read time | **Alternative:** a stored flag updated on every variant | **Trade-off:** one index probe per metadata read; no rows are ever updated, and a third variant needs no update of the earlier ones (2026-12-06)
- **Decision:** advisory lock per issuer + id | **Alternative:** a series table locked with `FOR UPDATE` | **Trade-off:** no extra table; a hash collision only serialises two unrelated ingests (2026-12-06)
- **Decision:** fixed-length series key in the index | **Alternative:** index on issuer and id | **Trade-off:** the lookups hash first; an issuer of any length can never exceed PostgreSQL's index entry size (2026-12-06)
- **Decision:** last fetch failure kept for 30 seconds | **Alternative:** retry on every request | **Trade-off:** an issuer that just recovered waits up to 30 seconds; a failing or hostile issuer gets at most one request per 30 seconds (AC-10, EC-5) (2026-12-06)
- **Decision:** TLS and DNS failures count as temporary (`503`) | **Alternative:** permanent (`422`) | **Trade-off:** a misconfigured issuer is retried by the publisher; the spec lists only "connection fails" and these are failures to connect (2026-12-06)
- **Decision:** test CA generated by a compose step at environment start | **Alternative:** the tests restart the OFC with a CA file | **Trade-off:** the CA exists before the OFC starts, so `ofc serve` can require a readable file (AC-17) without restarting containers in the middle of the suite; still nothing committed (2026-12-06)

## Implementation

- **Core:** package `ingest` (`ReportIngest`, `IssuerKeys`, `ReportRecords` with the SQL in `ReportQueries`, `ReportInfo`, `ReportRefusedException`); in `fetch` the new `IssuerJwksFetcher` and `TrustedCertificates`, `SafeFetcher.fetchDocument` (body and media type) and `FetchException.isTemporary()`; `JwkSet.parse(json, uniqueKids)`; `ArtifactStore.store(…, InTransaction)` runs the report row in the store's transaction. Migration `V4__report.sql` (table `report`, index `report_variants` on series key, payload digest and digest). `off-core` 0.1.0 is now a dependency of the core.
- **Server:** `ReportRoutes` (`POST /v1/reports`), the `report` object in `ArtifactRoutes.metadataBody`, `violations` in problem responses (`ProblemException.Violation`), `--fetch-ca-file` / `OFC_FETCH_CA_FILE` in `GatewayOptions` (one `SafeFetcher` for gateway and issuer JWKS); new problem codes `REPORT_REJECTED`, `ISSUER_JWKS_UNUSABLE`, `REPORT_ID_NOT_ACCEPTED` (422) and `ISSUER_JWKS_UNAVAILABLE` (503, retryable), all in `openapi.yaml` with `ReportMetadata`, `ReportObject` and `Violation`.
- **Tests:** `IssuerKeysTest` (cache rules with a hand-moved clock), `ReportIngestTest` (every outcome on embedded PostgreSQL, including two variants at the same time), `ReportQueriesExplainTest` (100,000 reports), `TrustedCertificatesTest` and `SafeFetcherTest` (HTTPS with a certificate made by `keytool` at test time, temporary vs. permanent), `ReportRoutesTest` (HTTP, logs, OpenAPI contract), `GatewayServeTest` (CA file, exit code 2), `ReportIngestE2EIT` (AC-21). `TestReports` (core test-jar) generates issuer keys and signs reports with the JDK at test time; nothing key-like is committed.
- **Deviations from the plan:**
  - The test TLS material is written to `/tmp/ofc-test-tls` on the runner (`OFC_TEST_TLS_DIR`) instead of a git-ignored folder in the repository, so that no root-owned files end up in the checkout; the script is `deploy/test-tls.sh`.
  - A report whose bytes are already held as a report is answered from the store without reading the body again through off-core; the `Content-Digest` check still runs first.
  - Issuer URIs longer than 2048 characters (the id limit) are answered `422 ISSUER_JWKS_UNUSABLE` without a fetch and are never cached, so that 1,000 cache entries cannot hold megabytes of keys.
  - The issuer in log lines is scheme, host and path without the port (`FetchPolicy.describe`, as for the gateway JWKS).
- **Verified locally:** `./mvnw -B verify` green with the coverage gates. `ReportIngestE2EIT`, `PublisherE2EIT` and `UploadE2EIT` (20 tests) ran green against the runnable JAR (`-Xmx160m`) with embedded PostgreSQL, the file blob store, the test gateway and the issuer HTTPS server with the CA from `deploy/test-tls.sh`; the container tests need the CI test environment, as before.
