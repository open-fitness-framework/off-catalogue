# Product Requirements Document

> Created with `/init` on 2026-12-06 from [`docs/briefing.md`](briefing.md). Specification: [Open Fitness Framework (OFF) 0.3 draft](https://github.com/open-fitness-framework/off-specification/blob/main/spec/0.3/open-fitness-framework-spec.md). Builds on [`off-core`](https://github.com/open-fitness-framework/off-core) 0.1.0.

## Vision

The OFF Catalogue (OFC) is the repository and discovery service of the OFF reference implementation. It stores every artifact an `ArtifactRef` can point to and serves the exact bytes it received, by digest. It publishes versioned fitness profiles and assertion definitions, ingests signed fitness reports, and lets people and agents find which reports exist for a snapshot and which profiles exist for a purpose. Evaluators can then build their requests from pinned, retrievable artifacts, without a central registry.

The OFC is one place to publish and find artifacts. It is never a trust authority: it makes no claim about validity, trust or fitness. Which reports count is decided by each evaluator's own trust policy, in the OFF Evaluator (OVA).

## Target group

- **Report issuers** (OFE deployments) who publish signed reports and their evidence, usually from a pipeline.
- **Profile and definition publishers** (communities, standards teams, sponsors) who publish versioned profiles and assertion definitions authored elsewhere.
- **Evaluators and agents** (the OVA request builder, third-party agents) who look for the reports about a snapshot and retrieve pinned artifacts by id and digest.
- **People** who browse the profiles, definitions, issuers and reports for a snapshot on read-only web pages.

Reading is public. Publishers authenticate through the shared gateway of the combined OFE + OFC + OVA deployment.

## Core functions (roadmap)

The first version implements the OFF core of specification 0.3-draft and no extensions. It provides:

- a content-addressed artifact store with pinned retrieval: reports, profiles and definitions in PostgreSQL; evidence and all other artifact types in an S3-compatible object store;
- publication of profiles and definitions, validated with off-core;
- report ingest with signature verification against the issuer's published JWKS;
- indexes and a search API over snapshot bindings, definitions with their parameters, purposes and issuers.

An issuer directory, read-only web pages and a DCAT view complete v1. The feature list is in [`features/INDEX.md`](../features/INDEX.md).

## Success criteria

- Every artifact is served byte-identical to what was submitted. Pinned retrieval with a wrong digest never returns content.
- The search for a snapshot binding returns all reports about it, including negative ones: results are never filtered by outcome.
- At ingest:
  - a forged report (signature not matching the issuer's JWKS) is rejected;
  - a correctly signed report from an issuer the OFC has never seen is accepted;
  - a report whose issuer publishes no JWKS, or no key with its `kid`, is rejected;
  - an unreachable JWKS gives a retryable rejection, and nothing is stored.
- At publication, these are rejected:
  - a profile whose definitions cannot be resolved;
  - a changed profile or definition without a new version;
  - a new version or digest under an id owned by another publisher.
- The OVA request builder can fetch everything it needs for the scenarios of Appendix A and the two core-only guides (INSPIRE road network, tree-vitality orthoimagery) from the OFC alone. The clinical-trial guide needs extensions E1, E2 and E4 and is out of scope for v1 (PROJ-11).
- With 1 million reports in the catalogue, on the CI runner (p95, server-side):
  - search by snapshot binding: ≤ 50 ms;
  - search by a set of requirements: ≤ 200 ms;
  - pinned retrieval of a report, profile or definition: ≤ 20 ms;
  - report ingest with the issuer JWKS cached: ≤ 200 ms.

  No query on the report tables uses a sequential scan.
- E2E and performance tests pass with the OFC container limited to 512 MB. Idle memory (RSS) is at most 256 MB.

## Constraints

- **Language and build:** Java 21 minimum (tested on 21 and 25), Maven Wrapper, multi-module; the same quality gates as off-core. Details in [`docs/stack.md`](stack.md).
- **Dependencies:** `org.open-fitness-framework:off-core` as a released version from Maven Central only (0.1.0 at `/init`), never a snapshot or a source build.
- **License:** Apache License 2.0.
- **Architecture:**
  - `off-catalogue-core` holds the domain and knows no HTTP; `off-catalogue-server` is the HTTP adapter and also serves the pages;
  - the HTTP API is described by a hand-written OpenAPI 3.1 document, and responses are tested against it;
  - storage split: reports, profiles and definitions (at most 1 MiB each) as bytes in PostgreSQL, in the same transaction as their index rows; evidence and the other artifact types in an S3-compatible blob store (filesystem store for development and tests), write-once and keyed by SHA-256;
  - bytes are streamed in and out, never rewritten, reformatted or fully buffered beyond 1 MiB;
  - keyset pagination only;
  - no API field or page claims validity (no "verified", "valid" or "trusted").
- **Security:**
  - writes need a gateway-signed JWT: `iss`, `aud`, `exp` and `nbf` checked, ES256 or RS256 against the gateway's JWKS, plus one configurable role claim. Without a configured gateway, the write endpoints are off and reads keep working;
  - the gateway `sub` is recorded as publisher provenance, separate from the report issuer;
  - the first publisher of an artifact id owns it; only the owner may add versions or digests under it. Report ids and evidence are excluded;
  - report signatures are verified once, at ingest, against the issuer's JWKS, fetched with the network controls of Section 13: HTTPS only, private and loopback addresses blocked unless allowlisted, and redirect, size and time limits;
  - size limits and a media-type allowlist in the app; rate limiting at the gateway.
- **Data protection:** GDPR. The personal data the OFC stores is the gateway `sub`, kept private as provenance, and an optional publisher label from a gateway claim, which the deployment's publisher terms declare public (PROJ-5). Uploads are not inspected for personal data; the publisher terms of the deployment say evidence must not contain any. All stored evidence is public in v1.
- **Hosting:** none in this project. The OFC is delivered as an OCI image on GHCR. It runs in the combined OFE + OFC + OVA deployment, which owns the environments, the gateway, secrets, backups (PostgreSQL and the bucket), monitoring and an EU data location. See [`docs/operations.md`](operations.md).
- **Retention:** artifacts are kept indefinitely, so that old decisions can be reproduced. Withdrawal only hides an artifact from search. Deletion for legal reasons is an operator command that leaves a tombstone (`410 Gone`).
- **Performance:**
  - designed for 1 million reports, with the budgets above;
  - lazy initialisation (the S3 client on first use, Flyway only in `ofc migrate`), a small connection pool when idle, streamed results, and only bounded caches.
- **UI language(s):** English only (pages, API messages, OpenAPI descriptions); no i18n.
- **Spec tracking:** the OFC tracks `0.3-draft`. Ambiguities are raised as issues on the specification repository.
- **Factory runtime:** the job image needs a JDK (`.factory/Dockerfile`). It has no Docker daemon, so integration tests use embedded PostgreSQL. A real PostgreSQL and MinIO run only in the CI test environment.
- **Schedule:** no fixed date. v1 is done when the success criteria above pass.

## Non-goals

- Trust decisions, fitness decisions and any claim of validity or fitness; storing fitness decisions.
- Extensions: status-list hosting (E4) and access-controlled evidence (E2) come later.
- Authoring tools for profiles and definitions.
- Federation between catalogues and harvesting from other sources.
- Assessing or storing the data assets themselves.
- Accounts, passwords, API tokens or OIDC flows inside the OFC (they belong to the gateway).
- Storing reports whose signature cannot be checked.
- Deleting artifacts or transferring id ownership through the API.
- Running a hosted OFC (staging, production) from this project.
