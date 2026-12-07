# Design: PROJ-11 Specification Examples End to End

**Spec:** [spec.md](spec.md)

The three core examples of the specification are copied into the repository byte for byte. A small, self-contained helper program (Java with nothing but the JDK) reads them, signs the reports when they are loaded, serves the example issuers' public keys over HTTPS, plays a test gateway, and publishes everything through the OFC's public API. A compose file starts that helper next to the OFC, PostgreSQL and MinIO. The scenario checks then ask the OFC what an OVA request builder would ask, and compare every answer with the copied files. The OFC itself does not change.

## A) Components
```
vendor/off-specification/                 the copy of the examples (AC-1 to AC-3)
+-- examples/appendix-a/                  unchanged from off-specification spec/0.3/examples/ at 6caf96d,
+-- examples/inspire-road-network/        including src/ with the published TEST-ONLY keys
+-- examples/tree-vitality-orthoimagery/
+-- SOURCE.md                             repository, commit, path, dates, the Apache-2.0 notice,
|                                         the test keys
+-- LICENSE                               the Apache License 2.0 text
+-- SHA256SUMS                            the SHA-256 of every vendored file
+-- .gitattributes, .gitignore            no line-ending conversion; signed reports (*.jwt) never committed

scripts/examples/sync                     run by a person with a commit: replaces the copy, rewrites
|                                         SOURCE.md and SHA256SUMS (AC-2); the only thing that downloads
+-- tests/                                unit tests against a local Git repository (no network)

off-catalogue-examples/                   new Maven module, JDK only (no libraries), never in the image
+-- Json, Jcs                             strict JSON reading and the JCS form (RFC 8785)
+-- Es256                                 ES256 with deterministic signatures (RFC 6979) and with
|                                         random ones (gateway tokens)
+-- Examples                              reads the vendored examples: artifacts, definitions, profiles,
|                                         reports with key and kid (from src/manifest.json), requests
+-- IssuerHost                            serves each issuer's JWKS at its issuer URI over HTTPS
+-- Gateway                               test gateway: key pair generated at start, JWKS over HTTP,
|                                         short-lived publisher tokens for the loader
+-- Loader                                waits for /readyz, signs and checks the reports, publishes
                                          definitions and profiles, ingests reports; exit code and
                                          messages name the step, file, issuer and problem code

deploy/compose.examples.yml               the example environment (AC-4, AC-5, EC-8)
+-- db, s3, s3-bucket, migrate            taken from compose.test.yml (extends), no ports published
+-- examples-tls, examples-health-token   one-off: test CA + TLS certificate for the six issuer
|                                         hosts (deploy/test-tls.sh), health token; in a volume
+-- issuer-host                           JDK image; network aliases = the six issuer host names
+-- gateway                               JDK image; the OFC's gateway JWKS URL points here
+-- ofc                                   ${IMAGE}, published on ${OFC_EXAMPLES_PORT:-8080}
+-- loader                                one-off, JDK image, starts after the OFC is healthy

deploy/examples/e2e.sh                    the CI run (AC-15): starts the environment with ${IMAGE},
                                          loader exit 0 (AC-5), second run only 200 (AC-6), then the
                                          scenario checks; logs on failure, always cleaned up

off-catalogue-e2e/…/ExamplesE2EIT         the scenario checks AC-9 to AC-14 for all six requests,
                                          every expected value read from the vendored files

.factory/setup.json                       check "compose-examples" (AC-8), check "examples-sync"
                                          (script tests), "e2e" also runs deploy/examples/e2e.sh
README.md, docs/operations.md, CHANGELOG  how to start it, what it holds, test-only (AC-16)
```

## B) Data Model
Nothing new is stored by the OFC; the example environment uses its normal tables and bucket.

The vendored copy:
- every file of the three example folders exactly as Git stores it upstream, including the human-edited sources in `src/`, the decisions and the trust policies (they are part of the examples; the OFC never receives trust policies);
- `SHA256SUMS`: one line per file, sorted by path; the tests compare the copy with it and with the digests in each example's `artifacts.json` (EC-3 names the file);
- the signed reports (`*.jwt`) are never written to the repository; they exist only in memory while loading or testing.

What the helper derives from the copy, never from typed values:
- **definitions and profiles:** the `artifacts.json` entries whose document `type` is `AssertionDefinition` or `FitnessProfile` (12 and 3);
- **reports:** the `src/manifest.json` entries with a signing key: the formatted credential file, the TEST-ONLY key and the `kid`; the pinned digest comes from `artifacts.json` (7 reports);
- **issuers:** the credential `issuer` of each report, with the public part of its key and its `kid` (6 issuers);
- **requests:** `request.json` or `requests/*.json` of each example (6 requests).

## C) Technical Decisions
- **The helper uses only the JDK.** In the environment it runs in a plain JDK container that compiles the module's sources with `javac` when it starts: no build step before `docker compose up`, no Maven, no download of libraries, and nothing of it enters the OFC image. In the repository it is an ordinary Maven module, so Spotless, Error Prone, NullAway, the tests and a coverage gate apply to it. It therefore has its own small JSON reader, JCS writer and ES256 signer; a test compares its JCS with off-core's on every example document.
- **Deterministic signatures as in RFC 6979.** The JDK signs ECDSA with random numbers, so the signer computes the nonce as RFC 6979 prescribes and does the P-256 arithmetic itself (only 7 test reports, speed and side channels do not matter). Every signature is checked with the JDK's verifier, and the digest of every JWS with the digest the example pins, before anything is sent (EC-4). The JWS header is the one the specification's build uses (`alg`, `cty`, `kid`, `typ` in JCS form).
- **Issuer keys at the real issuer URIs.** The OFC fetches `https://validator.example/issuer` and the other five exactly as in production. The issuer host carries the six host names as network aliases, listens on port 443 with a certificate of a throwaway test CA (made by the existing `deploy/test-tls.sh` at every start), and the OFC trusts that CA (`OFC_FETCH_CA_FILE`) and allows these private addresses (`OFC_FETCH_ALLOWED_HOSTS`). A test checks that the aliases, the certificate names and the allowlist equal the issuer hosts of the vendored examples.
- **A test gateway inside the environment.** Its key pair is generated when it starts; the OFC fetches its JWKS over plain HTTP on the internal network (host on the allowlist). It hands short-lived publisher tokens to the loader on the internal network only; nothing of it is published on the host. All artifacts are published by one fixed test publisher, so a second run owns the same ids.
- **The loader is safe to run again.** Every answer `200` (unchanged) or `201` (stored) is accepted; a `503` is retried until the loader's time limit (default 120 seconds), then it fails naming the issuer (EC-2) or the file. Any other answer stops it with a non-zero exit code, the file and the problem `code` (AC-7). It first waits for `/readyz` (EC-1). Started with `OFC_LOADER_EXPECT=unchanged`, it also fails on any `201`: CI uses this to prove that the second run changed nothing (AC-6).
- **CI through the existing E2E step.** The pipeline already runs the `e2e` command of `.factory/setup.json` with the image built for the pull request (and the release runs the same command). Appending `deploy/examples/e2e.sh` makes every pull request start the example environment with that image under its own compose project and port (8180 in CI), so no workflow file changes. The script runs the loader twice and then the scenario checks (`ExamplesE2EIT`, skipped in the normal E2E run).
- **Discovery as a request builder does it.** The checks use only the public read API: profile by purpose, definitions by id + digest, reports by asset kept when `validFrom` ≤ `evaluatedAt`, reports by snapshot and profile with their `matches` (recomputed from the vendored profile and credentials with off-core's JCS), `404` for every pinned digest the OFC does not hold, and the issuer directory. Every response is also checked against the OpenAPI document, as in the other E2E tests.
- **No validity wording.** The loader, the helper and the documentation say "published", "stored", "listed", never "valid", "verified" or "trusted"; the README states that the environment lists candidates.

## D) Dependencies
- No new runtime dependencies. The new module has none at all; its tests use JUnit, AssertJ and off-core (to compare the JCS form).
- New container image in the example environment only: `eclipse-temurin:21-jdk-noble` (pinned by digest), the JDK the image build already uses.

## E) Backend Needed?
No change to the OFC. The feature adds test code, a compose environment and documentation.

## F) Operations
- **New dependencies → health check:** none (the example environment is for tests and demos, never deployed).
- **New state → `state`:** none.
- **New secrets (names only):** none. The TEST-ONLY keys are published by the specification; the gateway key, the TLS material and the health token are generated at every start and never committed.
- **Feature flag:** none.
- **Pipeline:** no workflow change; `.factory/setup.json` gets two checks and a longer `e2e` command. `deploy/compose.examples.yml` and `deploy/examples/` are new (listed in the pull request).
- **Image build:** the `Dockerfile` build stage copies the new module's `pom.xml` (the reactor reads every module), not its sources; the runtime image is unchanged.

## Decision Log
- **Decision:** JDK-only helper compiled in a JDK container at start | **Alternative:** a Python loader (needs `cryptography` and `rfc8785` installed at every start) or a loader image built with Maven (needs a build step and downloads) | **Trade-off:** own JSON, JCS and RFC 6979 code to maintain, covered by tests against off-core and the pinned digests (2026-12-07)
- **Decision:** CI through the `e2e` command of `setup.json` | **Alternative:** a new job in `ci.yml` that builds the image again | **Trade-off:** the E2E step takes a few minutes longer, but it tests exactly the image of the pull request and the release runs it too (2026-12-07)
- **Decision:** vendor the whole example folders including `src/`, decisions and trust policies | **Alternative:** only the files the OFC receives | **Trade-off:** more files, but the copy is byte-identical to upstream and the kids and keys come from the specification's own manifest (2026-12-07)
- **Decision:** issuer host and gateway as two services from the same code | **Alternative:** one combined service | **Trade-off:** compiles twice at start (seconds), but each role is visible in the compose file as the spec describes it (2026-12-07)

## Implementation
- **Vendored copy:** `vendor/off-specification/examples/` holds the three example folders byte for byte (86 files, including `src/` with the six TEST-ONLY keys), with `SOURCE.md`, `LICENSE` (Apache 2.0; the specification repository has no separate license file for its code components at `6caf96d`, its README states the license), `SHA256SUMS`, `.gitattributes` (`* -text`) and `.gitignore` (`*.jwt`). `scripts/examples/sync_examples.py` (Python standard library and git) produced it; its unit tests run against a local Git repository as the check `examples-sync`.
- **Helper module `off-catalogue-examples`:** `Json`, `Jcs`, `Es256` (RFC 6979 with its own P-256 arithmetic; every signature checked with the JDK), `Examples`, `IssuerHost`, `Gateway`, `Loader`. All seven reports signed by it have exactly the pinned digests, so the RFC 6979 nonces and the JCS form agree byte for byte with the specification's Python build. Coverage 92 % lines, 90 % branches (gate 80 % / 70 %).
- **Rehearsal without Docker:** the factory's container has no Docker daemon. The whole flow ran once against the real OFC JAR with embedded PostgreSQL, the file blob store, the issuer host on port 443 and the gateway, with a JVM hosts file mapping the six issuer host names: the loader published all 22 artifacts (`201`), the second run answered `200` for all of them, and `ExamplesE2EIT` passed its 31 checks. The compose environment itself first runs in the pull request's CI.
- **Deviations from the plan:** none in substance. The JWS header (`alg`, `cty`, `kid`, `typ`) and the `kid`s come from each example's `src/manifest.json`, as planned. The gateway sends the roles claim `roles` with `ofc:publish` (the OFC's defaults) and the label claim `org_name`.
- **Assumption:** `docker compose` on the CI runner supports `extends` with `!reset` (Compose 2.24 or later; the GitHub runners ship a newer one).
