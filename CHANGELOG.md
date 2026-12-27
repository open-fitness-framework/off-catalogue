# Changelog

All notable changes to the OFF Catalogue (OFC) are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html). New entries go under
`## [Unreleased]`; `scripts/release/prepare <version>` turns that section into `## [<version>] - <date>`
(runbook "Release" in `docs/operations.md`).

## [0.1.2] - 2026-12-27

### Changed
- PROJ-7: off-core 0.3.0 (was 0.1.0), the version the OVA uses. Report ingest is stricter: a report whose assessment starts after it ends, or ends after the report's `issuedAt`, is refused with `REPORT_REJECTED` and the violation `VALIDITY_ORDER`. Before, the OFC stored such reports although an evaluation does not admit them. Reports already stored are not checked again.
- PROJ-12: `docs/operations.md` describes Cloudflare R2 as the S3 store, with its bucket lock rules and the extra steps of a legal deletion (checked against its documentation, not yet against a live bucket).
- Updated runtime libraries: Flyway 13.15.0 and AWS SDK for Java 2.60.3.
- PROJ-2: CI builds and tests each Java version once per pull request: the delivery pipeline runs the checks on Java 21 and 25 (`java_versions`), the project's own `ci.yml` is removed, and the `lint` and `test` checks, which `./mvnw -B verify` already covers, are dropped.
- PROJ-17: The release runs on the shared release component of factory-pipelines (v0.5.0), with the performance run as a gate between its build and publish stages. What a release publishes is unchanged. New: a publish rehearsal on a tag `vX.Y.Z-rc.N` (image `off-catalogue-rehearsal`, GitHub pre-release); a registry read error now stops the run instead of counting as "not published"; `scripts/release/prepare` turns the `Unreleased` section into the version's section; with the GitHub App secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` (organisation or repository secrets) the next-snapshot pull request starts its checks on its own.

## [0.1.1] - 2026-12-08

The first complete release. 0.1.0 was tagged and its image pushed to GHCR, but its release did not
complete: it has no attestations and no GitHub Release. Everything listed under 0.1.0 in
[CHANGELOG.md](https://github.com/open-fitness-framework/off-catalogue/blob/v0.1.1/CHANGELOG.md) is
part of 0.1.1 unchanged.

### Fixed
- PROJ-14: The release scripts write their GitHub annotations to stderr, so that the results the release workflow captures from them (`registry publish-action`, `registry minor-tag`) stay clean.
- PROJ-14: Registry reads accept GHCR's lower-case `www-authenticate` and `link` headers, so that the release reads tags and digests from GHCR: the check for an already released version, the check of the pushed digest and the `X.Y` tag.

## [0.1.0] - 2026-12-07

### Added
- PROJ-1: Conventions check of the operations setup.
- PROJ-2: CI on Java 21 and 25, the image (`Dockerfile`, `ofc serve`, `ofc migrate`) and the test environment with PostgreSQL and MinIO (`deploy/compose.test.yml`) with E2E tests.
- PROJ-3: Health check: `/livez`, `/readyz` and `/health` with the components `db`, `storage` and `gateway-jwks`, version and commit.
- PROJ-4: Artifact store and pinned retrieval: bytes in PostgreSQL and the blob store (S3, filesystem), `/artifacts/sha256/{hex}`, resolution by id and digest.
- PROJ-5: Gateway authentication, publisher provenance and id ownership: gateway JWT and JWKS, publisher role and label, `GET /v1/publisher`, operator commands `ofc ownership reassign` and `ofc publisher pseudonymise`.
- PROJ-6: Publication of profiles and assertion definitions: validation with off-core, resolvable pins, immutable versions.
- PROJ-7: Report ingest: strict JWS and credential structure, signature check against the issuer's JWKS with the network controls of Section 13, equivocation flag.
- PROJ-8: Indexes and search API: snapshot binding, requirements (definitions with parameters), purposes, definitions used.
- PROJ-9: Issuer directory: `GET /v1/issuers` with the JWKS link, keys used and report count.
- PROJ-10: Performance run at 1 million reports (plan gate, p95 budgets, concurrent phase within 512 MB, idle memory) in every release and by hand, also locally with Docker; recommended PostgreSQL settings in `docs/operations.md`; the image returns unused heap when idle (G1 periodic collection, tight free-heap ratios, `MALLOC_ARENA_MAX=2`).
- PROJ-11: The specification examples end to end: Appendix A and the INSPIRE road network and tree-vitality guides vendored unchanged, a reusable example environment (`deploy/compose.examples.yml`) that loads them through the API, and discovery checks for their six documented requests in CI.
- PROJ-12: Withdrawal and legal deletion: `PUT`/`DELETE /v1/artifacts/sha256/{hex}/withdrawal` hides an artifact from search (`withdrawn=include` shows it, with `withdrawnAt`); operator commands `ofc artifact delete` (tombstone, `410`/`409 ARTIFACT_DELETED`, every S3 object version removed) and `ofc artifact lift-deletion`.
- PROJ-13: Application observability: JSON log lines with request ids (`X-Request-Id` taken over or generated) and an event catalogue in `docs/operations.md`; an access log (`http.request`, reads at `DEBUG`, writes at `INFO`); `OFC_LOG_LEVEL`; Prometheus metrics with `ofc_build_info` at `GET /metrics` on a separate management port (`OFC_METRICS_ENABLED`, `OFC_METRICS_PORT`).
- PROJ-14: Release of a versioned `linux/amd64` image to GHCR with SBOM and build provenance, and a GitHub Release with the runnable JAR and `SHA256SUMS`.
- PROJ-15: Read-only pages (`/`, `/profiles`, `/definitions`, `/issuers`, `/reports`, their detail pages and `/digests/<hex>`), styled after open-fitness-framework.org without JavaScript; `GET /v1/definitions`; the DCAT view `GET /dcat` (JSON-LD or Turtle); optional operator details (`OFC_OPERATOR_NAME`, `OFC_OPERATOR_URL`, `OFC_CONTACT_EMAIL`, `OFC_LEGAL_NOTICE_URL`, `OFC_PRIVACY_URL`); a preview of each pull request holding the specification examples.
- PROJ-16: Upload of evidence and other artifacts (methods, schemas, schema bundles, codelists, configurations) with size limits and a media-type allowlist per type.

[0.1.2]: https://github.com/open-fitness-framework/off-catalogue/releases/tag/v0.1.2
[0.1.1]: https://github.com/open-fitness-framework/off-catalogue/releases/tag/v0.1.1
[0.1.0]: https://github.com/open-fitness-framework/off-catalogue/tree/v0.1.0
