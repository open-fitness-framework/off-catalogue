# Features

> Central overview. `/init` created the feature map, `/write-spec` writes the specs, the factory maintains the status.

Next free ID: PROJ-18

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Done | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment (Java 21/25, image, PostgreSQL + MinIO in compose, minimal `serve` and `migrate`) | Platform | Done | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check (`db`, `storage`, `gateway-jwks`) | Platform | Done | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Artifact store and pinned retrieval: bytes in PostgreSQL and the blob store (S3, filesystem), `/artifacts/sha256/{hex}`, resolution by id + digest | Product | Done | [PROJ-4-artifact-store](PROJ-4-artifact-store/) |
| PROJ-5 | Gateway authentication, publisher provenance and id ownership: gateway JWT and JWKS, publisher role and label, `GET /v1/publisher`, operator commands for reassignment and pseudonymisation | Product | Done | [PROJ-5-gateway-auth-ownership](PROJ-5-gateway-auth-ownership/) |
| PROJ-6 | Profile and definition publication: off-core validation, resolvable pins, immutable versions | Product | Done | [PROJ-6-profile-definition-publication](PROJ-6-profile-definition-publication/) |
| PROJ-7 | Report ingest: strict JWS and credential structure, issuer JWKS signature check with Section 13 controls and cache, equivocation flag | Product | Done | [PROJ-7-report-ingest](PROJ-7-report-ingest/) |
| PROJ-8 | Indexes and search API: snapshot binding, requirements (definitions with parameters), purposes, definitions used | Product | Done | [PROJ-8-indexes-search](PROJ-8-indexes-search/) |
| PROJ-9 | Issuer directory: issuers from stored reports with their JWKS link, keys used and report count, `GET /v1/issuers` | Product | Done | [PROJ-9-issuer-directory](PROJ-9-issuer-directory/) |
| PROJ-10 | Performance at scale: 1M-report data set with realistic skew, plan gate on every statement run, the PRD's latency budgets (fail above 2×), memory limits; started manually, locally with Docker or by the release | Product | Done | [PROJ-10-performance-at-scale](PROJ-10-performance-at-scale/) |
| PROJ-11 | Specification examples end to end: Appendix A and the two core-only guides loaded through the API, discovery checks for the six documented requests, reusable example environment for the OVA | Product | Done | [PROJ-11-specification-examples-e2e](PROJ-11-specification-examples-e2e/) |
| PROJ-12 | Withdrawal and legal deletion: reversible withdrawal from search by owner or first publisher (`withdrawn=include`), withdrawn definitions refused in new profiles, operator deletion that keeps only a tombstone (`410`) and can be lifted | Product | Done | [PROJ-12-withdrawal-legal-deletion](PROJ-12-withdrawal-legal-deletion/) |
| PROJ-13 | Application observability: JSON logs with request ids and an event catalogue, `/metrics` on a management port | Product | Done | [PROJ-13-observability](PROJ-13-observability/) |
| PROJ-14 | Release: versioned image on GHCR (tag, checks and E2E on the built image, approval, SBOM and provenance, GitHub Release) | Product | Done | [PROJ-14-release](PROJ-14-release/) |
| PROJ-15 | Read-only pages and DCAT view: profiles, definitions (with `GET /v1/definitions`), issuers and reports as lists and detail pages, a service-only DCAT catalog, optional operator details, a preview with the specification examples | Product | Done | [PROJ-15-pages-dcat](PROJ-15-pages-dcat/) |
| PROJ-16 | Upload of evidence and other artifacts (methods, schemas, schema bundles, codelists, configurations): upload limits, media-type allowlist | Product | Done | [PROJ-16-artifact-upload](PROJ-16-artifact-upload/) |
| PROJ-17 | Release on the shared release component of factory-pipelines (v0.4.0): two stages with the performance gate between them, `.factory/release.json`, rehearsal tags `vX.Y.Z-rc.N`, project scripts reduced to `prepare` and `test-image`; delivery pipeline to v0.4.0 | Platform | Planned | [PROJ-17-shared-release-component](PROJ-17-shared-release-component/) |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-4 → PROJ-5 → PROJ-6 ∥ PROJ-7 ∥ PROJ-16 → PROJ-8 → PROJ-10 (also after PROJ-9, PROJ-12, PROJ-14)
P1: PROJ-3 (after PROJ-5) ∥ PROJ-13 (after PROJ-6, PROJ-7, PROJ-16) ∥ PROJ-9 (after PROJ-7) ∥ PROJ-12 (after PROJ-8, PROJ-9, PROJ-16) → PROJ-11 (after PROJ-8, PROJ-9) → PROJ-14
P2: PROJ-15 (after PROJ-11, PROJ-12) ∥ PROJ-17 (after PROJ-10, PROJ-14)
Product features start as soon as PROJ-2 is done.
```

Dependencies in detail (each spec's own Dependencies section decides; check it before every handover): PROJ-2 ← 1 · PROJ-3 ← 2, 4, 5 · PROJ-4 ← 2 · PROJ-5 ← 4 · PROJ-6 ← 4, 5 · PROJ-7 ← 4, 5 · PROJ-8 ← 6, 7 · PROJ-9 ← 7 · PROJ-10 ← 2, 4, 6, 7, 8, 9, 12, 14 · PROJ-11 ← 2, 4, 5, 6, 7, 8, 9 · PROJ-12 ← 4, 5, 6, 7, 8, 9, 16 · PROJ-13 ← 4, 5, 6, 7, 16 · PROJ-14 ← 2, 3 · PROJ-15 ← 4, 5, 6, 7, 8, 9, 11, 12, 16 · PROJ-16 ← 4, 5 · PROJ-17 ← 10, 14

The performance targets (PRD, `docs/operations.md` section 8) apply to every feature from PROJ-4 on: each new query on the report tables comes with an index and an `EXPLAIN` test. PROJ-10 adds the 1M-report harness and the budget gates.

**Status:** `Roadmap` (no spec yet) → `Planned` (spec written) → `Done` (merged; the factory sets it on the default branch). The progress in between is shown on the board.
