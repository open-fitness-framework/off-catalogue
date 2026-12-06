# Features

> Central overview. `/init` created the feature map, `/write-spec` writes the specs, the factory maintains the status.

Next free ID: PROJ-17

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Done | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment (Java 21/25, image, PostgreSQL + MinIO in compose, minimal `serve` and `migrate`) | Platform | Done | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check (`db`, `storage`, `gateway-jwks`) | Platform | Planned | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Artifact store and pinned retrieval: bytes in PostgreSQL and the blob store (S3, filesystem), `/artifacts/sha256/{hex}`, resolution by id + digest | Product | Done | [PROJ-4-artifact-store](PROJ-4-artifact-store/) |
| PROJ-5 | Gateway authentication, publisher provenance and id ownership: gateway JWT and JWKS, publisher role and label, `GET /v1/publisher`, operator commands for reassignment and pseudonymisation | Product | Done | [PROJ-5-gateway-auth-ownership](PROJ-5-gateway-auth-ownership/) |
| PROJ-6 | Profile and definition publication: off-core validation, resolvable pins, immutable versions | Product | Planned | [PROJ-6-profile-definition-publication](PROJ-6-profile-definition-publication/) |
| PROJ-7 | Report ingest: strict JWS and credential structure, issuer JWKS signature check with Section 13 controls and cache, equivocation flag | Product | Done | [PROJ-7-report-ingest](PROJ-7-report-ingest/) |
| PROJ-8 | Indexes and search API: snapshot binding, requirements (definitions with parameters), purposes, definitions used | Product | Planned | [PROJ-8-indexes-search](PROJ-8-indexes-search/) |
| PROJ-9 | Issuer directory: issuers from stored reports with their JWKS link, keys used and report count, `GET /v1/issuers` | Product | Planned | [PROJ-9-issuer-directory](PROJ-9-issuer-directory/) |
| PROJ-10 | Performance at scale: 1M-report data set, `EXPLAIN` gate, latency budgets, memory limits | Product | Roadmap | |
| PROJ-11 | Specification guides end to end: the OVA request builder's scenarios served by the OFC alone | Product | Roadmap | |
| PROJ-12 | Withdrawal and legal deletion: owner withdrawal from search, operator deletion with tombstone | Product | Roadmap | |
| PROJ-13 | Application observability: JSON logs with request ids and an event catalogue, `/metrics` on a management port | Product | Planned | [PROJ-13-observability](PROJ-13-observability/) |
| PROJ-14 | Release: versioned image on GHCR (tag, checks and E2E on the built image, approval, SBOM and provenance, GitHub Release) | Product | Planned | [PROJ-14-release](PROJ-14-release/) |
| PROJ-15 | Read-only web pages and DCAT view | Product | Roadmap | |
| PROJ-16 | Upload of evidence and other artifacts (methods, schemas, schema bundles, codelists, configurations): upload limits, media-type allowlist | Product | Done | [PROJ-16-artifact-upload](PROJ-16-artifact-upload/) |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-4 → PROJ-5 → PROJ-6 ∥ PROJ-7 ∥ PROJ-16 → PROJ-8 → PROJ-10
P1: PROJ-3 (after PROJ-5) ∥ PROJ-13 (after PROJ-6, PROJ-7, PROJ-16) ∥ PROJ-9 (after PROJ-7) ∥ PROJ-12 (after PROJ-8) → PROJ-11 (after PROJ-8, PROJ-9, PROJ-16) → PROJ-14
P2: PROJ-15 (after PROJ-8, PROJ-9)
Product features start as soon as PROJ-2 is done.
```

Dependencies in detail (each spec's own Dependencies section decides; check it before every handover): PROJ-2 ← 1 · PROJ-3 ← 2, 4, 5 · PROJ-4 ← 2 · PROJ-5 ← 4 · PROJ-6 ← 4, 5 · PROJ-7 ← 4, 5 · PROJ-8 ← 6, 7 · PROJ-9 ← 7 · PROJ-10 ← 7, 8 · PROJ-11 ← 6, 7, 8, 9, 16 · PROJ-12 ← 6, 7, 8 · PROJ-13 ← 4, 5, 6, 7, 16 · PROJ-14 ← 2, 3 · PROJ-15 ← 8, 9 · PROJ-16 ← 4, 5

The performance targets (PRD, `docs/operations.md` section 8) apply to every feature from PROJ-4 on: each new query on the report tables comes with an index and an `EXPLAIN` test. PROJ-10 adds the 1M-report harness and the budget gates.

**Status:** `Roadmap` (no spec yet) → `Planned` (spec written) → `Done` (merged; the factory sets it on the default branch). The progress in between is shown on the board.
