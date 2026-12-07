# PROJ-11: Specification Examples End to End

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-2 (test environment, E2E tests in CI)
- PROJ-4 (pinned retrieval and resolution by id + digest)
- PROJ-5 (gateway tokens, the fetcher's allowlist and CA file for issuer JWKS)
- PROJ-6 (publication of the examples' definitions and profiles)
- PROJ-7 (ingest of the examples' reports against their issuers' JWKS)
- PROJ-8 (search by purpose, asset, snapshot and profile)
- PROJ-9 (issuer directory)
- Specification: the worked examples in `off-specification` `spec/0.3/examples/` (Apache-2.0): Appendix A and the guides "Checking INSPIRE conformity of a road network" and "Selecting orthoimagery for tree-vitality training data"

## User Stories
- As the OVA request builder I want to find, for each documented request of the specification's core examples, the profile, its definitions and exactly the reports the request pins, using the OFC alone, so that I can build and reproduce those evaluations.
- As the OVA project (and anyone giving a demo) I want to start an OFC that already holds the core examples with one command so that I do not have to rebuild the issuers' key hosting myself.
- As the maintainer I want the examples' exact bytes to go through the real publication and ingest on every pull request so that a change that breaks the specification's own scenarios is caught before merge.

## Out of Scope
- The clinical-trial guide: it declares E1, E2 and E4, four of its five definitions are not published, and a core OFC cannot accept its profile
- Evaluating requests or reproducing the documented decisions (the OVA and `off-conformance` do that)
- Definition plug-ins: the OFC accepts the examples with off-core's generic checks only (PROJ-6, PROJ-7); the domain check of Appendix A's completeness definition (OFF §7.3) belongs to the evaluator
- The examples' trust policies, methods, schemas, configurations and evidence: trust policies come from the evaluator's own store; the other digests are illustrative and the bytes are not published
- Resolving report or profile refs by their location ids (e.g. `…/2026-0311.jwt`): they are fetched by digest; extra ids for unowned reports are not added
- A time filter on search (PROJ-8 keeps times as returned fields)
- Publishing the example environment as an image or deploying it anywhere
- Updating the vendored examples automatically

## Acceptance Criteria

**Vendored examples**
- [ ] AC-1: Given the repository, then it holds the examples `appendix-a`, `inspire-road-network` and `tree-vitality-orthoimagery` unchanged from `off-specification` `spec/0.3/examples/` at commit `6caf96d`, with a source note (repository, commit, path, date) and the Apache-2.0 notice; a test compares every vendored file with the digests the example's `artifacts.json` lists and with a committed list of file digests.
- [ ] AC-2: Given a sync script, when a person runs it with a commit, then it replaces the vendored copy with that commit's three examples and updates the source note; no test, build or environment downloads the examples.
- [ ] AC-3: Given the vendored `TEST-ONLY-*.private.jwk.json` files, then they are the only private keys in the repository and no JWS is committed; the reports are signed when they are loaded (ES256 over the JCS form of the `*.credential.json`, deterministic signatures as in RFC 6979) with the example's key, and each JWS has exactly the digest the example's `artifacts.json` and requests pin. The secret scan of the repository passes.

**Example environment**
- [ ] AC-4: Given `deploy/compose.examples.yml` and an OFC image, when it is started with the one command the README documents, then it runs the OFC with PostgreSQL and MinIO; a host that serves each example issuer's JWKS (the public part of its TEST-ONLY key, with the `kid` of its reports) at the issuer URI over HTTPS with a test certificate the OFC trusts; and a test gateway whose signing key is generated at start and never committed.
- [ ] AC-5: Given the environment has started, then a one-off loader publishes the 12 definitions and 3 profiles and ingests the 7 reports through the OFC's API with a test gateway token, and exits `0`; afterwards the OFC answers reads on the documented port.
- [ ] AC-6: Given the loader runs again against an OFC that already holds the examples, then every request answers as an identical re-submission (`200`), nothing changes, and it exits `0`.
- [ ] AC-7: Given an artifact is refused (any answer other than `200`, `201`, or a `503` that clears within the loader's time limit), then the loader exits non-zero, naming the file and the problem code.
- [ ] AC-8: Given `.factory/setup.json`, then a check validates `deploy/compose.examples.yml` like the `compose-test` check does for the test environment.

**Scenario checks (for each of the six documented requests)**
- [ ] AC-9: Given a documented request, when `GET /v1/profiles?purpose=<the request's purpose>` is called, then it lists an item with the digest of the request's profile, and `GET /artifacts/sha256/<that digest>` returns bytes identical to the vendored `profile.json`.
- [ ] AC-10: Given the request's profile, then every definition it pins resolves by id + digest (`/v1/artifacts/resolve`, PROJ-4) to bytes identical to the vendored definition file, and `GET /v1/profiles?definition=<its id>` lists the profile.
- [ ] AC-11: Given the request, when all pages of `GET /v1/reports?assetId=<the request's assetId>` are read and the items with `validFrom` at or before the request's `evaluatedAt` are kept, then their digests are exactly the digests of the request's `reportResources`, and `GET /artifacts/sha256/<digest>` returns for each the JWS bytes the request pins.
- [ ] AC-12: Given the request, when `GET /v1/reports` is called with its `snapshotId` and its profile (`profile`, `profileDigest`), then it lists every report of the example about that snapshot, including reports whose outcomes are negative, each with `matches` naming exactly the profile requirements whose statement one of its records carries (every example report matches at least one).
- [ ] AC-13: Given the request, then its trust policy and every other artifact it or its reports pin that the OFC does not hold (methods, schemas, configurations, evidence) answer `404` by digest; the checks derive every expected value from the vendored files, never from values typed into the tests.
- [ ] AC-14: Given the loaded examples, then `GET /v1/issuers` lists the six example issuers, each with `jwksUrl` equal to its issuer URI and the `kid` of its reports.

**CI and documentation**
- [ ] AC-15: Given a pull request, then CI starts the example environment with the image built for it and runs AC-5, AC-6 and AC-9 to AC-14; a failure fails the pull request.
- [ ] AC-16: Given `README.md`, then it shows how to start the example environment, which examples and documented requests it holds, that its keys and gateway are for testing only and the environment must never hold real data, and that resolvers fetch report and profile refs whose `id` is a location (e.g. `…/2026-0311.jwt`) by digest, because the OFC holds documents under their own `id`.
- [ ] AC-17: Given any response, log line or document of this feature, then nothing says or implies that an example report is valid, trusted or fit; the OFC lists candidates.

## Edge Cases
- EC-1: The OFC is not ready yet when the loader starts → the loader waits for `/readyz` within its time limit, then fails naming the step.
- EC-2: An example issuer's JWKS host is not up when a report is ingested → `503 ISSUER_JWKS_UNAVAILABLE`; the loader retries within its time limit, then fails naming the issuer.
- EC-3: A vendored file was changed by hand → AC-1 fails naming the file.
- EC-4: A report signed at load time does not have the pinned digest (e.g. non-deterministic signatures) → the loader fails naming the report before ingesting it.
- EC-5: The sync script brings examples whose digests changed → the scenario checks use the new vendored requests and files; no test value needs editing (AC-13).
- EC-6: The INSPIRE request of 2026-05-15 also pins the two reports about the 2026-03 snapshot → the asset search of AC-11 finds them; the snapshot search of AC-12 for 2026-05 does not, as expected.
- EC-7: The tree-vitality report of `frsl.example` (valid from 2026-11-25) → kept for the request of 2026-11-27 and not for those of 2026-11-16.
- EC-8: The example environment's OFC port is already taken on the host → the README names the variable that changes it.

## Technical Requirements (optional)
- Vendoring as in `off-conformance` (its PROJ-11): the same pinned commit, a source note, a person-run sync script. The TEST-ONLY keys are published by the specification for testing; `off-specification` and `off-conformance` commit them, and their secret scans accept them.
- The loader and the JWKS host are the project's own test code; nothing of them goes into the OFC image.
- The example environment reuses the services of `deploy/compose.test.yml` where it can; the image is a variable, as in the test environment.

## Open Questions
- [ ] _none_

## Product Decisions
- Scope: Appendix A and the two core-only guides (INSPIRE road network, tree-vitality orthoimagery): 3 profiles, 12 definitions, 7 reports, 6 documented requests. The clinical-trial guide needs E1, E2 and E4 and unpublished definitions, so it is out of scope for v1; the PRD success criterion is reworded accordingly (2026-12-07).
- Report and profile refs in the examples use location ids (e.g. `…/1.0.0.json`, `…/2026-0311.jwt`), while the OFC holds documents under their own `id`. Resolvers fetch such refs by digest (OFF §4.3 allows a registry); the OFC adds no extra ids. Definition refs use the definition `id` and resolve by id + digest (2026-12-07).
- The tests show discovery the way a request builder would do it: profile by purpose, reports by asset, kept when `validFrom` is at or before `evaluatedAt`, which gives exactly the pinned reports for all six requests. The OFC gets no time filter; search items already carry `validFrom` (2026-12-07).
- A reusable example environment (`deploy/compose.examples.yml`) holds the examples, so that the OVA's tests and demos get an OFC with them from one command; this feature's E2E tests use the same setup (2026-12-07).
- The examples are vendored at a pinned commit with their TEST-ONLY keys, and the reports are signed at load time, as in `off-conformance`: exact bytes, no download during tests, no committed JWS (2026-12-07).
