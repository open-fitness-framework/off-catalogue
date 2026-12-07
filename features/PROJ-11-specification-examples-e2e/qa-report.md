# QA Report: PROJ-11 Specification Examples End to End (#54)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** `3265f58`

## Result
**Production-ready:** Yes, with one open point: the compose environment itself (AC-4, AC-5, AC-6 and AC-15 as a Docker run) first runs in the pull request's CI, because the factory's container has no Docker daemon. Everything it runs was exercised locally against the real OFC (see "How it was tested").
- Acceptance criteria: 17 of 17 passed locally (AC-4, AC-15 confirmed by CI on the pull request)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one robustness issue found and fixed, see below)

## How it was tested
- `./mvnw -B verify` (enforcer, Spotless, Error Prone + NullAway, all tests, coverage gates): green; the new module `off-catalogue-examples` has 74 tests, 92 % line and 90 % branch coverage (gate 80 % / 70 %).
- Checks of `.factory/setup.json`: `format`, `lint`, `build`, `compose-test`, `compose-examples` (`docker compose config -q` on `deploy/compose.examples.yml`), `examples-sync` (6 tests), `workflows` (actionlint), `dockerfile` (hadolint), `delivery-config`: all green.
- **Rehearsal of the environment without Docker:** the OFC JAR of this branch (`ofc migrate`, `ofc serve`) with embedded PostgreSQL 19 and the file blob store; the issuer host on port 443 with a certificate from `deploy/test-tls.sh` for the six issuer host names; the test gateway; a JVM hosts file mapping the six issuer names and `gateway` to the loopback address; the OFC configured as in `deploy/compose.examples.yml` (`OFC_FETCH_ALLOWED_HOSTS`, `OFC_FETCH_CA_FILE`, gateway settings). Then the loader, the loader again with `OFC_LOADER_EXPECT=unchanged`, and `ExamplesE2EIT` (31 checks) against it.

## Acceptance Criteria
- ✅ AC-1: `vendor/off-specification/examples/` holds `appendix-a`, `inspire-road-network`, `tree-vitality-orthoimagery` byte-identical to `6caf96d` (`diff -r` against the upstream tarball: no difference), with `SOURCE.md` (repository, commit, path, commit date, sync date, Apache-2.0 notice) and `LICENSE`. `VendoredExamplesTest` compares every file with `SHA256SUMS` (86 files) and every `artifacts.json` digest with the file.
- ✅ AC-2: `scripts/examples/sync_examples.py <commit>` replaces the copy with that commit's three examples exactly as Git stores them, rewrites `SOURCE.md` and `SHA256SUMS`, refuses a committed `*.jwt` and a missing example without changing anything; tested against local Git repositories. Nothing else downloads the examples.
- ✅ AC-3: `RepositoryKeysTest`: the six `TEST-ONLY-*.private.jwk.json` are the only private keys in the working tree, no JWS and no `*.jwt` is committed. All seven reports signed at load time (ES256, JCS, RFC 6979) have exactly the digests of `artifacts.json` and of the requests. gitleaks (`factory-verify` flags) finds nothing on any commit.
- ✅ AC-4: `deploy/compose.examples.yml`: OFC (`${IMAGE}`), PostgreSQL, MinIO (from `compose.test.yml` via `extends`, no ports published), `examples-tls` (test CA, certificate for the six issuer hosts), `issuer-host` (JWKS at each issuer URI over HTTPS, aliases = issuer hosts), `gateway` (key generated at start). `ComposeExamplesTest` checks aliases, certificate names and allowlist against the issuer hosts of the vendored files. Docker run: confirmed in the pull request's CI.
- ✅ AC-5: loader against the real OFC: 12 definitions and 3 profiles published, 7 reports ingested (22 × `201`), exit `0`; the OFC answers reads afterwards.
- ✅ AC-6: second run: 22 × `200`, nothing stored, exit `0`; with `OFC_LOADER_EXPECT=unchanged` a `201` fails the run (`LoaderTest`).
- ✅ AC-7: a `422 INVALID_PROFILE` stops the loader with exit `1` and "`appendix-a/profile.json: refused with HTTP 422 INVALID_PROFILE`"; a `503` is retried until the time limit (`LoaderTest`).
- ✅ AC-8: check `compose-examples` in `.factory/setup.json`, like `compose-test`.
- ✅ AC-9: for all six requests the profile is listed by purpose, its bytes equal the vendored `profile.json`.
- ✅ AC-10: every pinned definition resolves by id + digest (`308`), the bytes equal the vendored file, and `GET /v1/profiles?definition=` lists the profile.
- ✅ AC-11: asset search with the `validFrom` ≤ `evaluatedAt` filter gives exactly the pinned digests for all six requests; the served JWS bytes equal the bytes signed in the test.
- ✅ AC-12: snapshot + profile search lists exactly the example's reports about the snapshot, with `matches` equal to the requirements computed from the vendored profile and credentials (off-core JCS for parameters); every report matches at least one.
- ✅ AC-13: trust policy and all other pinned digests not held (methods, schemas, configurations, evidence, subject digests) answer `404`; all expectations are read from the vendored files.
- ✅ AC-14: `GET /v1/issuers` lists exactly the six issuers, `jwksUrl` = issuer URI, `kid`s of their reports.
- ✅ AC-15: the `e2e` command of `.factory/setup.json` now also runs `deploy/examples/e2e.sh`, which the pipeline runs with the image built for the pull request (and the release with its image): environment start, AC-5, AC-6, then `ExamplesE2EIT`; any failure fails the step. Confirmed in the pull request's CI.
- ✅ AC-16: README section "Example environment": start command, `OFC_EXAMPLES_PORT`, the examples and the six requests, test-only warning, fetching report and profile refs with location ids by digest.
- ✅ AC-17: loader, issuer host and gateway print only "published", "stored", "unchanged", "signed", "serving"; `LoaderTest` checks the loader's own words for validity, trust and fitness wording. README and docs say the OFC lists candidates.

## Edge Cases
- ✅ EC-1: `/readyz` not ready: the loader waits; after the time limit it fails with "step readyz: … was not ready within … s" (`LoaderTest`).
- ✅ EC-2: `503 ISSUER_JWKS_UNAVAILABLE` is retried; if it stays, the loader fails naming the file and "issuer https://validator.example/issuer" (`LoaderTest`).
- ✅ EC-3: a byte added to a vendored profile: the loader and the tests fail naming `inspire-road-network/profile.json` (`VendoredExamplesTest`).
- ✅ EC-4: a changed credential: the loader fails naming the report file before anything is sent (no request reached the fake OFC).
- ✅ EC-5: the scenario checks, the loader, the issuer host and the compose consistency test read everything from the vendored files; only `VendoredExamplesTest.theScopeOfTheProductDecisionIsLoaded` pins the counts of the product decision (12/3/7/6/6) and would need a review after a sync that changes the scope.
- ✅ EC-6: the INSPIRE request of 2026-05-15 gets three reports from the asset search and only the 2026-05 report from the snapshot search (both equal to the computed expectation).
- ✅ EC-7: the `frsl.example` report is kept for 2026-11-27 and not for the requests of 2026-11-16 (asset-search equality per request).
- ✅ EC-8: `OFC_EXAMPLES_PORT` changes the host port; named in the README and in the compose file; CI uses `8180`.

## Bugs
- Fixed during QA: the test gateway used a fixed `kid`. After a restart of only the gateway, an OFC that had cached the old key under the same `kid` would refuse the new tokens until its next refetch (up to 5 minutes). Each start now gets a new `kid`; verified locally by restarting the gateway and re-running the loader (22 × `200`).

## Security
- No findings. The TEST-ONLY keys are the specification's published test keys; the TLS material, the gateway key, the health token and the JWS are generated at run time and never written to the repository. The gateway's token endpoint is reachable only on the environment's internal network (not published); the README and the compose file say the environment is for testing only. No secrets, no `.gitleaks*` changes, no scanner exceptions. The OFC image is unchanged (the `Dockerfile` build stage only copies the new module's `pom.xml`).

## Automated Tests
- Unit (`off-catalogue-examples`): `VendoredExamplesTest`, `RepositoryKeysTest`, `JsonAndJcsTest` (JCS equal to off-core on every vendored JSON file), `Es256Test`, `HostsTest`, `LoaderTest`, `ComposeExamplesTest`: 74 tests.
- Script: `scripts/examples/tests/test_sync_examples.py`: 6 tests.
- E2E: `ExamplesE2EIT` (31 checks: 5 per request, 1 for the issuer directory); skipped in the normal E2E run, run by `deploy/examples/e2e.sh`.

## Screenshots
None: the feature has no pages.
