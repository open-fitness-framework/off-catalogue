# PROJ-5: Gateway Authentication, Publisher Provenance and Id Ownership

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-4 (artifact store: the write path that ownership and provenance extend, and the read endpoints that show the publisher label)

## User Stories
- As a publisher's pipeline I want to check my gateway token against the OFC before I publish so that I find a wrong audience, a missing role or an expired token before an upload fails.
- As a profile or definition publisher I want the ids I publish first to be mine so that nobody else can add versions under them.
- As a later publishing feature (PROJ-6, PROJ-7, PROJ-16) I want one checked caller (`sub`, role, label) and one write path that checks ownership and records provenance so that every upload follows the same rules.
- As someone browsing the catalogue I want to see a public label of the gateway account that published an artifact so that I can tell publishers apart before I apply a trust policy.
- As an operator I want to reassign ids and pseudonymise a publisher with a command so that ownership disputes, identity-provider moves and GDPR erasure requests need no hand-written SQL.
- As the combined deployment I want writes closed unless the gateway is configured, and reads working either way.

## Out of Scope
- Any upload endpoint: the six blob-store types with upload limits and the media-type allowlist (PROJ-16), profiles and definitions (PROJ-6), reports (PROJ-7)
- Accounts, passwords, API tokens, OIDC flows; TLS termination, CORS and rate limiting (gateway)
- Roles beyond one claim check: no roles per artifact kind, no nested claim paths (e.g. `realm_access.roles`)
- Ownership by id prefix or by proof of domain control; transferring ownership through the API; listing the ids a publisher owns
- The `gateway-jwks` health component (PROJ-3); this feature only keeps the cache it reads
- Issuer JWKS fetching (PROJ-7), which reuses this feature's fetcher and allowlist
- Showing labels on pages or in the DCAT view (PROJ-15); withdrawal and legal deletion (PROJ-12)
- Removing a `sub` from logs already collected (the combined deployment's log retention applies)

## Acceptance Criteria

**Gateway configuration**
- [ ] AC-1: Given `OFC_GATEWAY_ISSUER`, `OFC_GATEWAY_AUDIENCE` and `OFC_GATEWAY_JWKS_URL` are all set, when `ofc serve` starts, then the gateway is on and the event `gateway.configured` is logged with the issuer and the scheme, host and path of the JWKS URL. Given only one or two of them, then `ofc serve` exits with code `2` and names the missing settings.
- [ ] AC-2: Given none of the three is set, when `ofc serve` starts, then it starts, logs `gateway.not_configured`, every authenticated endpoint answers `503` with a problem code saying that no gateway is configured (writes are switched off), and all public endpoints and `/readyz` answer as before.
- [ ] AC-3: Given `OFC_GATEWAY_JWKS_URL` is not an absolute URL, or uses `http` for a host that is not on `OFC_FETCH_ALLOWED_HOSTS`, or any scheme other than `https` and `http`, then `ofc serve` exits with code `2`.

**Token check (every authenticated endpoint)**
- [ ] AC-4: Given a request with `Authorization: Bearer <token>`, then the token is accepted only if all of these hold: it is a compact JWS; its header names `alg` `ES256` (P-256) or `RS256` (at least 2048-bit key) and a `kid`, and has none of `crit`, `jku`, `jwk`, `x5u` and `x5c` (other header members are ignored); the gateway JWKS holds a key with that `kid` for that algorithm and the signature verifies with it; `iss` equals the configured issuer; `aud` equals the configured audience or is an array containing it; `exp` is present and not past and `nbf`, if present, is not in the future, both with 60 s tolerance; `sub` is a non-empty string of at most 255 characters that does not start with `erased:` (AC-25).
- [ ] AC-5: Given a missing, malformed or refused token (any part of AC-4 fails, e.g. `alg` `none` or `HS256`, a `crit` header, a wrong audience), then the answer is `401` with `WWW-Authenticate: Bearer` and one problem code that does not say which check failed; the event `gateway.token_rejected` names the failed check and never contains the token.
- [ ] AC-6: Given a token, then no claim other than `iss`, `aud`, `exp`, `nbf`, `sub`, the role claim and the label claim is read, and no claim value is logged except `sub` (as `publisher`).
- [ ] AC-7: Given the claim named by `OFC_GATEWAY_ROLE_CLAIM` (default `roles`) is a string equal to `OFC_GATEWAY_ROLE_VALUE` (default `ofc:publish`) or an array containing it, then the caller is a publisher; otherwise the caller is authenticated but not a publisher. `GET /v1/publisher` reports which (AC-12).

**Gateway JWKS**
- [ ] AC-8: Given the gateway is configured, then its JWKS is fetched in the background at start (the start never waits for it) and refetched every 5 minutes; a token with a `kid` that is not in the cached JWKS causes one refetch, at most one such refetch every 30 seconds.
- [ ] AC-9: Given a refetch fails, then tokens are checked against the last fetched copy while it is younger than `OFC_GATEWAY_JWKS_MAX_AGE` (default 1 hour), and `gateway.jwks_fetch_failed` is logged with scheme, host, path and cause. Given no copy or only an older one, then authenticated endpoints answer `503` with `Retry-After` and a problem code; public endpoints and `/readyz` are not affected.
- [ ] AC-10: Given the JWKS is fetched (network controls of Section 13), then: the URL uses `https`, or `http` only for a host on `OFC_FETCH_ALLOWED_HOSTS`; every resolved address is checked, and loopback, private, link-local, unique-local, unspecified and multicast addresses are refused unless the host is on the allowlist; the connection goes to the checked address; at most 3 redirects are followed, each checked by the same rules; a response larger than the size limit (default 64 KiB) or slower than the time limit (default 5 s) is refused. A refused fetch counts as a failed fetch (AC-9).
- [ ] AC-11: Given a fetched JWKS, then only public EC P-256 and RSA keys of at least 2048 bits are used; a JWKS that is not a JSON object with a `keys` array, or that contains private key members, is refused as a whole and logged.

**Publisher endpoint**
- [ ] AC-12: Given a valid token, when `GET /v1/publisher` is requested, then the answer is `200` JSON with `sub`, `publisher` (`true` when the role claim matches, AC-7) and `label` (only when the caller has one, AC-13), and `Cache-Control: no-store`. A valid token without the role still gets `200`.

**Publisher label**
- [ ] AC-13: Given `OFC_GATEWAY_PUBLISHER_LABEL_CLAIM` is set and the token's claim of that name is a string of 1 to 128 characters without control characters, then that string is the caller's label. Given the setting is not set or the claim is missing, then the caller has no label; given the claim is present but not such a string, then the caller has no label, `gateway.label_invalid` is logged without the value, and the request goes on.

**Ownership (the store's write path)**
- [ ] AC-14: Given a publisher stores an artifact under an id the OFC does not hold, then the publisher's `sub` becomes the id's owner in the same transaction that adds the id.
- [ ] AC-15: Given an id with an owner, when another publisher stores under it, then the store is refused with a reason saying the id belongs to another publisher and nothing is stored or changed, also when the exact id + digest pair is already held. The owner may add digests under it (PROJ-4 rules apply).
- [ ] AC-16: Given two publishers store under the same new id at the same time, then exactly one becomes the owner and the other's store is refused as in AC-15.
- [ ] AC-17: Given a `report` id, then no owner is recorded or checked, and any publisher may add report digests under it; `evidence` has no id and no owner.
- [ ] AC-18: Given an id is held, when a digest of another artifact type is stored under it (by anyone, including the owner), then the store is refused and nothing changes: every digest under one id has the same artifact type.

**Provenance**
- [ ] AC-19: Given a store records a new digest or adds a new id to a digest, then the publisher's `sub`, its label (if any) and the time are recorded with it; a store that records nothing new records no provenance.
- [ ] AC-20: Given the read endpoints of PROJ-4, then the metadata of a digest (`GET /v1/artifacts/sha256/{hex}`) has `publisherLabel`, the label recorded when the digest was first stored, and each ref of `GET /v1/artifacts?id=…` has `publisherLabel`, the label recorded when that id + digest pair was added; the field is left out when no label was recorded.
- [ ] AC-21: Given any response of a public endpoint, then it contains no `sub`; only `GET /v1/publisher` contains one, the caller's own.
- [ ] AC-22: Given a store, then every event it logs carries `publisher` with the `sub`.

**Operator commands**
- [ ] AC-23: Given `ofc ownership reassign --to <sub> --id <id>`, then the owner of that id becomes `<sub>`; given `--from <old-sub>` instead of `--id`, then every id owned by `<old-sub>` moves to `<sub>`. The command prints the number of ids changed, logs `ownership.reassigned` and exits `0`; afterwards the new owner may add digests under those ids and the previous owner is refused (AC-15).
- [ ] AC-24: Given neither or both of `--id` and `--from`, an empty `--to` or one starting with `erased:`, an id the OFC does not hold, or a `report` id, then `ofc ownership reassign` changes nothing, writes the reason to stderr and exits `2`.
- [ ] AC-25: Given `ofc publisher pseudonymise --sub <sub>`, then every recorded occurrence of that `sub` (owner of ids, provenance) is replaced by one new random pseudonym of the form `erased:<uuid>`, which no token can carry, and every label recorded by that `sub` is removed. The command prints the pseudonym and the number of records changed and exits `0`; the event `publisher.pseudonymised` carries the pseudonym and the counts, never the erased `sub`. Afterwards a token with that `sub` owns none of these ids, and the public responses show no label for its publications.
- [ ] AC-26: Given either command, then it needs only the database settings, runs from the image like `ofc migrate`, and changes everything or nothing (one transaction).

**Contract, performance and documentation**
- [ ] AC-27: Given `openapi.yaml`, then it describes `GET /v1/publisher` with a bearer security scheme, every response and problem code of this feature and the new `publisherLabel` fields, and the E2E tests validate every response against it.
- [ ] AC-28: Given at least 100,000 stored artifacts in embedded PostgreSQL, then the query plan of every lookup this feature adds (owner of an id, ids owned by a `sub`, provenance records of a `sub`) uses an index and no sequential scan.
- [ ] AC-29: Given the E2E tests in the test environment, with ES256 and RS256 gateway keys generated at test time and no private key committed, then `GET /v1/publisher` is tested with valid tokens (with and without the role, with and without a label) and answers `401` for an expired token, a wrong issuer, a wrong audience, an unknown `kid` and `alg` `none`.
- [ ] AC-30: Given `docs/operations.md`, then it lists the final configuration names of this feature, records the GDPR decision on provenance (row "Erasure requests for publisher provenance"), describes the runbooks "Ownership reassignment" and "Erasure of publisher provenance" with the commands, and states the requirements on the gateway: a `sub` that is unique and stable across identity providers, a label claim that the publisher terms declare public, and its JWKS host on `OFC_FETCH_ALLOWED_HOSTS` if it is on a private network.

## Edge Cases
- EC-1: A token sent in a query string or a cookie, a second `Authorization` header, or a scheme other than `Bearer` → `401`.
- EC-2: An `Authorization` header longer than 8 KiB → refused without parsing the token: `401`, or `431` when the request's headers exceed the server's header size limit.
- EC-3: A `sub` with non-ASCII characters → compared byte for byte, no normalisation or case folding.
- EC-4: The gateway rotates its keys → the new `kid` triggers a refetch; tokens with the old `kid` keep working while the old key is in the JWKS.
- EC-5: Many tokens with random `kid`s → at most one refetch every 30 seconds, all of them `401`.
- EC-6: The JWKS URL redirects to a private address whose host is not on the allowlist → refused, a failed fetch (AC-9).
- EC-7: The label changes at the gateway → new publications carry the new label; earlier ones keep the label recorded at the time.
- EC-8: An id stored before this feature without an owner → no publisher can store under it until an operator assigns an owner with `ofc ownership reassign --id`.
- EC-9: A pseudonymised publisher comes back with the same `sub` → a publisher who owns nothing; its earlier ids stay with the pseudonym until reassigned.
- EC-10: `ofc publisher pseudonymise` for a `sub` that occurs nowhere, or `ofc ownership reassign` to the current owner → nothing changes, the command says so and exits `0`.
- EC-11: `ofc ownership reassign --from` for a `sub` that owns ids of several types → all of them move; the type lock (AC-18) is not affected.

## Technical Requirements (optional)
- Token check with the JDK's crypto and strict parsers, no JOSE library at runtime (`docs/stack.md`); the off-engine's gateway check (its PROJ-13) is the reference.
- The JWKS fetcher with the network controls of Section 13 and `OFC_FETCH_ALLOWED_HOSTS` is built so that PROJ-7 can reuse it for issuer JWKS; `java.net` stays limited to the fetcher and the S3 packages (ArchUnit).
- The ownership check and the write of a new id happen in one transaction, backed by a unique constraint (`docs/stack.md`).
- The later write endpoints (PROJ-6, PROJ-7, PROJ-16) answer `403` to callers who are not publishers (AC-7) and to a store refused by ownership (AC-15), as `docs/design-system.md` says.
- Configuration names as above; each setting is an `ofc serve` option with its `OFC_…` variable, like the existing options. No new secrets.
- E2E tests reach the test environment's gateway JWKS over an allowlisted host; how the test serves its JWKS to the OFC container is the factory's choice.

## Open Questions
- [ ] _none_

## Product Decisions
- PROJ-5 is the write layer only: gateway check, publisher role, provenance, ownership and the operator commands. The upload of the six blob-store types, with the upload limits and the media-type allowlist, becomes its own feature, PROJ-16 (2026-12-06).
- `GET /v1/publisher` is the one authenticated endpoint: publishers can check their pipeline's token before they publish, and the token check gets an end-to-end test without an upload endpoint (2026-12-06).
- The off-engine's gateway rules are taken over, with one role (`ofc:publish`) for every kind of publishing and no unauthenticated local mode: without a gateway, writes answer `503` and reads keep working (2026-12-06).
- The gateway JWKS may be fetched over plain HTTP only from a host on the allowlist, because the gateway often shares a private network with the OFC; every other host needs HTTPS (2026-12-06).
- Ownership is per exact id: the first publisher owns it, nobody else may write under it (not even an identical pair), report ids and evidence have no owner, and an id keeps the artifact type of its first publication, so that an id's versions are always one kind (2026-12-06).
- Trust policies match the signed report issuer (§8.2), not the uploading account. The gateway `sub` is personal data and an opaque identity-provider id, so it stays private and drives ownership; a public label from a configurable gateway claim helps people tell publishers apart, mainly for unsigned profiles and definitions. It is the gateway account's label, never a trust signal (2026-12-06).
- GDPR erasure requests for provenance: `sub` and label are kept as long as the artifacts (legitimate interest: ownership and provenance depend on them); on request an operator pseudonymises the `sub` and removes its labels, and the artifacts stay. This settles the open point in `docs/operations.md` (2026-12-06).
- Ownership reassignment and pseudonymisation are `ofc` commands instead of the documented SQL step planned at `/init`: they validate their input and are tested like the other commands, consistent with the legal-deletion command of PROJ-12 (2026-12-06).
- Ids stored before this feature have no owner and are not claimable through a write; only an operator assigns them. In a real deployment there are none, because PROJ-4 had no public write path (2026-12-06).
- Revision after the `/to-factory` pre-check: EC-2 allows `431`, because the server keeps Jetty's 8 KiB request-header limit and answers before the OFC sees the token; the settings follow the existing `ofc serve` options (option plus `OFC_…` variable), because the OFC has no configuration file. `docs/design-system.md`, `docs/stack.md`, `docs/PRD.md` and `docs/operations.md` now name `GET /v1/publisher` as the one non-public `GET` endpoint, plain HTTP for the gateway JWKS from allowlisted hosts and the optional public publisher label (2026-12-06).
