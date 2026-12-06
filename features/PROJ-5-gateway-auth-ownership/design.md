# Design: PROJ-5 Gateway Authentication, Publisher Provenance and Id Ownership

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- fetch
|   +-- SafeFetcher             one GET with the network controls of Section 13 (reused by PROJ-7)
|   +-- FetchPolicy             https only (plain http only where allowed), allowlist, size and time limits
|   +-- AddressRules            loopback, private, link-local, unique-local, unspecified, multicast
+-- jwks
|   +-- JwkSet                  strict parsing of a JWKS: public EC P-256 and RSA ≥ 2048 keys only
|   +-- JwksCache               last good copy, refresh every 5 min, one unknown-kid refetch per 30 s, max age
+-- ownership
|   +-- Publisher               the checked caller handed to the store: sub and optional label
|   +-- OwnershipAdmin          reassign ids, pseudonymise a publisher (one transaction each)
+-- store/ArtifactStore         write path now takes a Publisher: type lock, ownership, provenance
+-- db/migration V3             id table (type and owner), provenance tables, their indexes

off-catalogue-server
+-- gateway
|   +-- GatewaySettings         issuer, audience, JWKS URL, role claim and value, label claim, max age
|   +-- TokenVerifier           compact JWS check with the JDK's crypto (ES256, RS256) and the claim rules
|   +-- Authenticator           reads the Authorization header, answers 401 / 503, returns a Caller
|   +-- Caller                  sub, publisher yes/no, optional label
+-- PublisherRoutes             GET /v1/publisher
+-- ArtifactRoutes              publisherLabel in metadata and versions
+-- cli
|   +-- ServeCommand            gateway and fetch options, background JWKS fetch at start
|   +-- OwnershipCommand        ofc ownership reassign --to (--id | --from)
|   +-- PublisherCommand        ofc publisher pseudonymise --sub
+-- openapi.yaml                /v1/publisher with a bearer scheme, new problem codes, publisherLabel

off-catalogue-e2e
+-- TestGateway                 ES256 and RS256 keys generated at test time, JWKS served over HTTP to the OFC container
+-- PublisherE2EIT              valid tokens (role yes/no, label yes/no) and the five 401 cases
```

## B) Data Model

**Held id** (new, one row per id the OFC holds, including report ids):
- id (key, exact string)
- artifact type: fixed by the first publication under the id (type lock)
- owner: the `sub` of the first publisher; empty for report ids, and for ids stored before this feature (they wait for an operator)
- created at

**Digest provenance** (new, one row per digest stored from now on):
- digest (key), publisher `sub`, publisher label (optional), recorded at

**Id provenance** (new, one row per id + digest pair added from now on):
- id + digest (key), publisher `sub`, publisher label (optional), recorded at

The existing artifact and id tables stay as they are and are never updated. Pseudonymisation only changes the three new tables.

Indexes: held id by id (owner and type of an id); held id by owner (ids owned by a `sub`); both provenance tables by `sub` (records of a `sub`). The label of a digest and of a pair are read through the provenance keys. The migration fills the held-id table with every id that exists already (type from its artifacts, no owner).

Stored in: PostgreSQL (existing database `db`).

## C) Technical Decisions

- **The ownership check and the new id are written in one transaction.** The store first inserts the id row "if absent" (owner = the caller), then reads the row back with a shared lock. A unique key on the id makes two parallel first stores wait for each other: exactly one becomes the owner, the other sees the owner and is refused (AC-16). A refusal rolls the whole transaction back, so nothing is stored or changed. For blob-store types the same check runs once before the bytes go to the blob store, so a refused upload does not even leave an unreferenced blob in the normal case.
- **Refusals have their own store reasons:** id owned by another publisher, id without an owner (stored before this feature), and another artifact type than the id already has. The later upload endpoints map the first two to `403` (`docs/design-system.md`); the type lock follows the existing conflict reason.
- **Provenance is written only for what is new:** a new digest gets a digest provenance row, a new id + digest pair gets an id provenance row; a repeated store writes nothing.
- **The labels in the read endpoints** come from the provenance rows: metadata from the digest row, each version from its pair row. The versions query joins the pair row by its key, so it stays one index walk. `sub` never leaves the database except in `GET /v1/publisher` for the caller itself.
- **Token check with the JDK only.** Compact JWS split into three base64url parts (no padding, no other characters), header and payload parsed as strict JSON objects (duplicate names refused). ES256 uses the JDK's ECDSA in the raw `R‖S` format, RS256 the JDK's RSA PKCS#1. The checks run in a fixed order and stop at the first failure; the failed check is logged as a short name (`alg`, `aud`, `exp`, …), never the token or a claim value.
- **One `401` code, two `503` codes.** `AUTHENTICATION_FAILED` (`401`, `WWW-Authenticate: Bearer`) for every token problem; `GATEWAY_NOT_CONFIGURED` (`503`, no `Retry-After`, nothing to wait for) when the gateway settings are absent; `GATEWAY_JWKS_UNAVAILABLE` (`503` with `Retry-After`) when there is no usable copy of the gateway JWKS. Missing gateway is answered before the token is looked at; a malformed token is `401` even while the JWKS is unavailable.
- **The JWKS cache never blocks the start.** A background fetch runs at start; then every 5 minutes, or after 30 seconds when the last fetch failed. A token with an unknown `kid` triggers one refetch, at most one every 30 seconds for all requests together; the request waits for it (at most the fetch time limit), so that a key rotation works on the first token (EC-4). Without a copy younger than the max age, a request also tries a refetch under the same 30-second limit before it answers `503`.
- **The fetcher connects to the address it checked.** It resolves the host, checks every address, and opens the socket to a checked address itself; for `https` the TLS handshake still uses the host name (SNI and certificate check). It speaks a minimal HTTP/1.1 `GET` (`Connection: close`, identity encoding, `Content-Length`, chunked or read to the end), follows at most 3 redirects with the same checks, and stops at the size and time limits. The JDK `HttpClient` named in `docs/stack.md` cannot be pinned to an address, so it would resolve the host a second time and a DNS answer could change between check and connect (see Decision Log).
- **Allowlist (`OFC_FETCH_ALLOWED_HOSTS`):** comma-separated host names or IP literals, compared case-insensitively. A host on it may resolve to private addresses and, for the gateway JWKS only, may use plain `http`. Issuer JWKS fetching (PROJ-7) uses the same fetcher with plain `http` switched off.
- **Settings** are `ofc serve` options with an `OFC_…` variable, like the existing ones: `OFC_GATEWAY_ISSUER`, `OFC_GATEWAY_AUDIENCE`, `OFC_GATEWAY_JWKS_URL`, `OFC_GATEWAY_ROLE_CLAIM` (default `roles`), `OFC_GATEWAY_ROLE_VALUE` (default `ofc:publish`), `OFC_GATEWAY_PUBLISHER_LABEL_CLAIM`, `OFC_GATEWAY_JWKS_MAX_AGE` (default `1h`), `OFC_FETCH_ALLOWED_HOSTS`, `OFC_FETCH_MAX_BYTES` (default 65536), `OFC_FETCH_TIMEOUT` (default `5s`). Durations accept `30s`, `5m`, `1h` or ISO-8601 (`PT1H`).
- **Logging the publisher:** store events carry `publisher="<sub>"` (quotes and backslashes escaped), the same field for refused stores (`artifact.store_refused`). `publisher.pseudonymised` logs only the pseudonym and the counts.
- **Operator commands** use only the database options, run from the image like `ofc migrate`, validate their input before they connect, and print a short result. Invalid input → stderr and exit `2`. The pseudonym is `erased:` plus a random UUID; tokens with a `sub` starting with `erased:` are refused, so no caller can ever own those ids.
- **E2E gateway:** the test JVM generates an ES256 and an RS256 key pair, serves their JWKS with the JDK's small HTTP server on the runner (port 8099), and the OFC container reaches it as `host.docker.internal` (added to `deploy/compose.test.yml` with the gateway settings and that host on the allowlist). The OFC starts before the tests, so its first background fetch fails; the first token triggers the refetch.

## D) Dependencies

- `off-catalogue-core`: Jackson 3 `jackson-databind` (strict JSON for the JWKS; already the project's JSON library, now also used by the core).
- No JOSE library. Test keys and tokens are made with the JDK in the tests. TLS tests generate a throwaway certificate with the JDK's `keytool` at test time.

## E) Backend Needed?

Yes: token check, JWKS fetching, ownership and provenance in PostgreSQL, operator commands.

## F) Operations

- **New dependencies → health check:** the gateway JWKS (`gateway-jwks`, not critical) is already listed in `docs/operations.md` and `.factory/delivery.json`; the health component itself is PROJ-3. `/readyz` is unchanged.
- **New state → `state`:** none new; three tables in the existing database `db`. The JWKS cache is memory only.
- **New secrets (names only):** none.
- **Pipeline:** `deploy/compose.test.yml` gets the gateway settings, the allowlist and `host.docker.internal` for the OFC service, so that the E2E tests serve the gateway JWKS from the runner.
- **Documentation:** `docs/operations.md` gets the final configuration names, the GDPR decision on provenance, the runbooks "Ownership reassignment" and "Erasure of publisher provenance", and the gateway requirements.
- **Feature flag:** none (the gateway settings switch the write layer on).

## Decision Log

- **Decision:** own small HTTP/1.1 client over a socket to the checked address | **Alternative:** JDK `HttpClient` after an address check | **Trade-off:** about 300 lines of careful code instead of a JDK class; in return AC-10's "the connection goes to the checked address" holds without DNS rebinding gaps. Still only JDK classes (`java.net`, `javax.net.ssl`), kept in the `fetch` package (2026-12-06)
- **Decision:** separate provenance tables | **Alternative:** extra columns on the artifact and id tables | **Trade-off:** one more key lookup per read; the PROJ-4 rows stay write-once and pseudonymisation touches only the new tables (2026-12-06)
- **Decision:** one held-id table for type lock and owner | **Alternative:** an owner table plus a type check over all digests of the id | **Trade-off:** report ids get a row without owner; the type lock is one key lookup instead of a scan over the versions (2026-12-06)
- **Decision:** unknown-kid refetch waits for the result | **Alternative:** refuse and refetch in the background | **Trade-off:** one request may wait up to the fetch time limit; a key rotation does not cost the first publisher a failed upload (2026-12-06)
- **Decision:** retry after 30 seconds when a background fetch fails | **Alternative:** fixed 5-minute schedule | **Trade-off:** a few more requests to a failing gateway; the OFC recovers quickly when it starts before the gateway (2026-12-06)

## Implementation

- **Core:** `ownership` (`Publisher`, `OwnershipAdmin` with the SQL in `OwnershipQueries`), `fetch` (`SafeFetcher`, `FetchPolicy`, `AddressRules`), `jwks` (`JwkSet`, `JwksCache`, `Base64Url`). `ArtifactStore.store` takes the `Publisher` as its first parameter; new store reasons `ID_OWNED_BY_ANOTHER_PUBLISHER`, `ID_WITHOUT_OWNER`, `CONFLICTING_ID_TYPE`. Migration `V3__ownership_and_provenance.sql` with the tables `held_id`, `artifact_provenance`, `artifact_id_provenance`.
- **Server:** `gateway` (`TokenVerifier`, `Authenticator`, `Caller`, `GatewaySettings`), `PublisherRoutes`, `publisherLabel` in `ArtifactRoutes`; problem codes `AUTHENTICATION_FAILED`, `GATEWAY_NOT_CONFIGURED`, `GATEWAY_JWKS_UNAVAILABLE`; `Retry-After` now only on retryable `503`s (blob store, gateway JWKS). Commands `ofc ownership reassign` and `ofc publisher pseudonymise`; gateway and fetch options of `ofc serve` in `GatewayOptions`.
- **Tests:** ownership, type lock, provenance and the race of parallel first stores on embedded PostgreSQL; `EXPLAIN` tests for every new lookup on 100,000 artifacts; fetcher tests against a scripted loopback server (redirects, limits, slow drips, broken responses) and an HTTPS server with a certificate generated by `keytool` at test time; token checks with ES256/RS256 keys generated at test time (`TestGateway`, server test-jar, reused by the E2E tests); E2E `PublisherE2EIT`.
- **Deviations from the plan:**
  - The on-demand refetch has two separate 30-second limits: one for unknown `kid`s, one for "no usable copy". With one shared limit, the first request after a failed start would use up the budget and the key rotation right after it would wait 30 seconds.
  - `docs/stack.md` named the JDK `HttpClient` for JWKS; it now names the JDK socket and TLS classes of the fetcher, with the reason (see Decision Log).
  - A `sub` containing NUL or unpaired surrogates is refused like an empty one (check `sub`): PostgreSQL cannot store such text, and the store would fail with an internal error.
- **Verified locally:** `./mvnw -B verify` green with the coverage gates. The E2E suite ran green against the runnable JAR with embedded PostgreSQL, the fake S3 and the test gateway on the job host (the two container tests need the CI test environment, as in PROJ-4). The operator commands were run from the runnable JAR against that database.
