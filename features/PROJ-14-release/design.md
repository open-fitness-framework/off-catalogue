# Design: PROJ-14 Release: Versioned Image on GHCR

**Spec:** [spec.md](spec.md)

The release follows the structure of off-engine's release (its PROJ-16, pull request open-fitness-framework/off-engine#71) without the Maven Central parts. It changes no application code: `ofc version`, the JAR manifests, the image labels and `/health` already take the version and the commit from the build (PROJ-2, PROJ-3). The release sets the version, builds once, tests what it built and, after one approval, publishes exactly that.

## A) Components
```
.github/workflows/release.yml       the release workflow (tag vX.Y.Z, manual dry run, dry run on PRs)
+-- prepare                         release or dry run? tag form, tag on main, version not released yet
|                                   (no GitHub Release, no image tag); script tests. Nothing is built
|                                   before this passes
+-- checks (Java 21 and 25)         versions + CHANGELOG.md section, ./mvnw -B verify, JAR checks
|                                   (Implementation-Version of every JAR, `ofc version`); on Java 21 also
|                                   the reproducible-build check and the SBOM of the runnable JAR; keeps
|                                   ofc-X.Y.Z.jar and its SBOM as a workflow artifact
+-- image                           builds the linux/amd64 image once (with SBOM and provenance) into a
|                                   registry that lives only inside the job; checks the labels,
|                                   `ofc version` and /health; runs deploy/compose.test.yml with exactly
|                                   that image and the E2E tests; scans it; keeps it unchanged as an OCI
|                                   archive (and its SBOM) as a workflow artifact
+-- dry-run (dry runs only)         SHA256SUMS and a preview of the release notes, kept with the JAR
+-- environment-check (releases)    the environment `release` exists and requires a reviewer; stops
|                                   otherwise, before the job that would wait for approval starts
+-- publish (environment `release`) waits for approval; pushes the tested OCI archive by digest
|                                   (X.Y.Z, X.Y if highest patch), attests image and JAR (provenance and
|                                   SBOM), then creates the GitHub Release
+-- next-snapshot                   pull request: next patch -SNAPSHOT and an empty "Unreleased"

scripts/release/                    Python standard library + bash, unit-tested without network
+-- prepare, set-version            release preparation (AC-5)
+-- check-version                   versions, no -SNAPSHOT anywhere, CHANGELOG.md section (AC-7, EC-7)
+-- resolve-mode                    first step of the workflow (AC-6, AC-12, AC-13, EC-4)
+-- registry                        reads tags and digests on GHCR (AC-1, AC-12, EC-1, EC-6)
+-- check-environment               the environment `release` requires a reviewer (AC-9)
+-- check-jars, check-reproducible  manifests and `ofc version`; two builds byte-identical (AC-4, AC-7)
+-- test-image                      labels, `ofc version`, test environment, /health, E2E (AC-4, AC-8)
+-- release-notes, changelog-section  notes of the GitHub Release (AC-3, EC-3)
+-- next-snapshot                   after the release (AC-11)
+-- dry-run                         the same checks locally, in a copy of HEAD
+-- tests/                          unit tests of the scripts

pom.xml                             CycloneDX plugin version (SBOM of the runnable JAR, run by the
                                    workflow only; the normal build is unchanged)
CHANGELOG.md, README.md, docs/operations.md (release runbook)
```

## B) Data Model
Nothing is stored by the application. The workflow hands files between its jobs as workflow artifacts:
- `jar-X.Y.Z`: `ofc-X.Y.Z.jar` (the runnable JAR from the Java 21 checks) and `ofc-X.Y.Z.jar.cdx.json` (its CycloneDX SBOM);
- `image-X.Y.Z`: the tested image as an OCI archive with unchanged digests, its digest and its SPDX SBOM;
- `image-scan-X.Y.Z`: the scan report (critical findings with and without a fix);
- dry runs only: `release-X.Y.Z-dry-run` with `SHA256SUMS` and the notes preview.

Kept 7 days for releases (long enough to re-run the publishing job after a failure, EC-1) and 14 days for dry runs.

Published by a release: the image tags `X.Y.Z` and `X.Y` on `ghcr.io/open-fitness-framework/off-catalogue`; attestations (provenance and SBOM) for the image and for `ofc-X.Y.Z.jar`; the GitHub Release `vX.Y.Z` with `ofc-X.Y.Z.jar`, the JAR's SBOM, the image SBOM and `SHA256SUMS`.

## C) Technical Decisions
- **One project-owned workflow, like `ci.yml`:** factory-pipelines pushes images only for deploying environments, and this project has none (spec).
- **Build once, test, publish the same bytes:** the image is built once into a registry that exists only inside the image job, tested by its digest and exported unchanged as an OCI archive. After approval the archive is copied to GHCR with unchanged digests and the pushed digest is compared with the tested one. The JAR is the one from the checks job, whose reproducibility was just shown. Nothing is rebuilt after the tests, and nothing reaches GHCR before the approval.
- **All writes in one job:** the spec allows write permissions only in the publishing job and the next-snapshot job, so the push, the attestations and the GitHub Release are steps of the one job `publish`. Every other job only reads.
- **Re-running after a failure (EC-1):** when the GitHub Release fails after the push, "Re-run failed jobs" repeats `publish` with the same tested image; it finds `X.Y.Z` already on GHCR with the tested digest, skips the push and creates the release. An image tag with a different digest, or an existing GitHub Release, stops the run (AC-12); a tag is never moved or deleted.
- **Already released (AC-12):** checked twice, in `prepare` before anything is built (with read rights), and again in `publish` right before the push.
- **The `X.Y` tag (EC-6):** moved only if no higher patch of that line is on GHCR yet, so a late patch of an old line moves only that line's tag.
- **Environment check (AC-9):** a read-only job asks the GitHub API for the environment `release` and stops unless it exists with at least one required reviewer. Without it, GitHub would create the environment on first use without protection and publish without approval.
- **Scan:** Trivy, the same pinned action as factory-pipelines. A critical finding with a fix stops the release; findings without a fix are listed in the notes (EC-3).
- **SBOMs:** the image SBOM comes from the image build (SPDX, in the image index); the JAR SBOM from the CycloneDX Maven plugin over the runtime dependencies of `off-catalogue-server`. Both are also published as GitHub SBOM attestations and attached to the release.
- **OCI `source` label at build time:** set by the workflow (as factory-pipelines does), so the `Dockerfile` stays as PROJ-2 made it.
- **Next-snapshot pull request:** opened with the workflow's token. Such a pull request starts no other workflows, so its required checks do not run on their own; the runbook tells the maintainer to close and reopen it (a token-free fix does not exist). The repository setting "Allow GitHub Actions to create and approve pull requests" is needed; without it the job pushes the branch and fails with a link to open the pull request by hand.
- **Dry run = the same jobs:** manual runs with `dry-run: true` and pull requests that touch the release setup run `prepare`, `checks`, `image` and `dry-run`; the environment check and `publish` do not run, nothing is pushed, attested or released. Without a section for the version in `CHANGELOG.md` a dry run warns and previews the "Unreleased" section, unless a version was given explicitly.

## D) Dependencies
- `cyclonedx-maven-plugin` (version in the parent POM, run only by the release workflow): the SBOM of the runnable JAR.
- Pinned GitHub Actions in addition to those of `ci.yml`: `docker/setup-buildx-action`, `docker/build-push-action`, `aquasecurity/trivy-action`, `actions/download-artifact`, `actions/attest-build-provenance`, `actions/attest` (SBOM attestations). `skopeo` from the runner image copies the OCI archive.

## E) Backend Needed?
No. This feature is build and release automation.

## F) Operations
- **New dependencies → health check:** none (GHCR is a release target, not a runtime dependency; already listed in `docs/operations.md` section 4).
- **New state → `state`:** none.
- **New secrets (names only):** none. The image is pushed with the workflow's `GITHUB_TOKEN`; attestations use GitHub's OIDC token at run time.
- **Feature flag:** none.
- `.factory/delivery.json` and `deploy/` are unchanged; the delivery pipeline keeps testing the image on every PR.

## Decision Log
- **Decision:** carry the tested image between jobs as an OCI archive copied with `skopeo --preserve-digests` | **Alternative:** push to GHCR under a temporary tag before approval | **Trade-off:** a large workflow artifact, but nothing reaches GHCR without approval (AC-9) (2026-12-07)
- **Decision:** push, attestations and GitHub Release in one job | **Alternative:** separate jobs as in off-engine | **Trade-off:** a re-run repeats the approval and the attestations, but write rights stay in one job as the spec requires (AC-15) (2026-12-07)
- **Decision:** the next-snapshot pull request's checks are started by the maintainer (close and reopen) | **Alternative:** a personal access token or a GitHub App secret | **Trade-off:** one manual click per release instead of a long-lived secret (2026-12-07)
- **Decision:** the `X.Y` tag moves only if no higher patch of the line exists | **Alternative:** always move it | **Trade-off:** one registry lookup, but EC-6 holds even for a late patch of an old line (2026-12-07)

## Implementation
- Built as planned: `.github/workflows/release.yml` with the jobs `prepare`, `checks` (Java 21 and 25), `image`, `dry-run`, `environment-check`, `publish` and `next-snapshot`, and the scripts in `scripts/release/` with 43 unit tests.
- The workflow starts on **every** tag (not only `v*`), so that the tag forms of EC-4 (`1.2.3` included) fail visibly in the first job instead of starting nothing.
- Registry lookups (`registry`, `resolve-mode`) talk to the registry API directly with the run's token. GHCR answers "denied" for a package that does not exist yet; before the first release this counts as "not published" with a warning, and the publishing job checks again with write rights right before the push.
- The image SBOM is read from the tested OCI archive (`image-sbom`), so the SBOM that is attested and attached is the one inside the published image.
- The JAR SBOM is built with the reactor (`-pl off-catalogue-server -am`), because a clean CI runner has no installed core module.
- The publishing job logs in with `docker login`: the attestation steps push with Docker's credentials, and skopeo reads them too.
- Next-snapshot PR: opened with the run's token; its checks are started by closing and reopening it (runbook). The repository setting "Allow GitHub Actions to create and approve pull requests" is needed and listed as a human step in `docs/operations.md` section 11.
