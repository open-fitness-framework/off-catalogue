# PROJ-14: Release: Versioned Image on GHCR

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-2 (CI and test environment: `Dockerfile`, `deploy/compose.test.yml`, E2E tests, image scan)
- PROJ-3 (health check: `/health` shows `version` and `commit`)

## Prerequisites (human)
Needed before the first real release, not for building this feature (the dry run needs neither):
- [ ] GitHub environment `release` with the maintainer as required reviewer, deployments limited to tags `v*`
- [ ] After the first release: the GHCR package `off-catalogue` made public (the organisation's default is private), so that the combined deployment can pull it

## User Stories
- As the combined deployment I want a versioned image on GHCR whose tested digest, provenance and SBOM I can verify so that I deploy exactly what was tested, without building anything.
- As the maintainer I want a release to be one version PR, one tag and one approval, with every check automatic and nothing published without my approval, so that releases are safe and repeatable.
- As a security-conscious operator I want an SBOM, build provenance and checksums for every artifact so that I can verify what I run.

## Out of Scope
- Publishing to Maven Central (`docs/stack.md`: nothing is published there)
- A moving `latest` tag; snapshot or nightly images; pre-release versions (`-rc`, `-beta`)
- `linux/arm64` images
- cosign or other signatures beyond GitHub artifact attestations
- Cutting the first release (`v0.1.0`): the maintainer's step when v1 is done
- Deploying anything (combined deployment project)

## Acceptance Criteria

**Published artifacts**
- [ ] AC-1: Given a release `X.Y.Z`, then `ghcr.io/open-fitness-framework/off-catalogue` has the tags `X.Y.Z` and `X.Y` for one `linux/amd64` image with the OCI labels `version`, `revision` (the tagged commit), `source`, `licenses` (`Apache-2.0`), `title` and `description`; `X.Y.Z` never moves, `X.Y` points at the highest released patch of that line, and no `latest` tag is created or moved.
- [ ] AC-2: Given the image and the runnable JAR, then each has an SBOM and a GitHub build-provenance attestation, so that `gh attestation verify` succeeds for each with `--repo open-fitness-framework/off-catalogue`.
- [ ] AC-3: Given the GitHub Release of tag `vX.Y.Z`, then its notes are the `CHANGELOG.md` section of `X.Y.Z` plus the image reference with digest, and it has `ofc-X.Y.Z.jar` (the runnable JAR) and `SHA256SUMS` covering every attached file.
- [ ] AC-4: Given a released image or JAR, then `ofc version`, the `Implementation-Version` of every JAR manifest, the image labels and `/health` (PROJ-3 AC-10) show `X.Y.Z`, and `/health` shows the tagged commit.

**Release flow**
- [ ] AC-5: Given the release preparation, then a helper script sets `X.Y.Z` in all POMs, and fails without changing anything if the version is not `MAJOR.MINOR.PATCH` or `CHANGELOG.md` has no section for it; the change reaches `main` through a normal pull request.
- [ ] AC-6: Given a tag `vX.Y.Z` on a commit reachable from `main`, then the release workflow starts; another tag form or a commit not on `main` makes it fail before anything is built.
- [ ] AC-7: Given a release run, then before anything is published it checks, and fails with a clear message otherwise: the tag version equals every POM version (no `-SNAPSHOT`), `CHANGELOG.md` has the section, `./mvnw -B verify` passes on Java 21 and 25, and a second build of the runnable JAR is byte-identical (reproducible build, `docs/stack.md`).
- [ ] AC-8: Given the same run, then it builds the image once from the tagged commit, runs `deploy/compose.test.yml` with exactly that image and the E2E tests against it, and scans it; it stops if a test fails or the scan finds a critical vulnerability with a fix available.
- [ ] AC-9: Given the checks pass, then the publishing job runs in the environment `release` and waits for approval; before that it checks that `release` requires at least one reviewer and stops otherwise. Without approval nothing is pushed and no GitHub Release is created.
- [ ] AC-10: Given approval, then exactly the tested image digest and the tested JAR are published (no rebuild), the tags of AC-1 are set, and then the GitHub Release of AC-3 is created.
- [ ] AC-11: Given a successful release, then a pull request sets all POMs to the next patch `-SNAPSHOT` version and adds an empty "Unreleased" section to `CHANGELOG.md`.
- [ ] AC-12: Given a version that is already released (its image tag or GitHub Release exists), then the run fails before publishing; the workflow never moves or deletes a version tag.

**Dry run**
- [ ] AC-13: Given the workflow started manually with `dry-run: true` (and optionally a version), then AC-7 and AC-8 run, the JAR, the image and the SBOMs are built and kept as workflow artifacts, no approval is requested, and nothing is pushed, attested or released.
- [ ] AC-14: Given a pull request that changes the release workflow, its scripts, the `Dockerfile` or the POM packaging, then CI runs the dry run.
- [ ] AC-15: Given the release workflow, then every third-party action is pinned to a commit SHA, `actionlint` passes, write permissions exist only in the publishing job (`packages`, `attestations`, `id-token`, `contents`) and in the job that opens the next-snapshot pull request (`contents`, `pull-requests`), and every other job only reads.

**Documentation**
- [ ] AC-16: Given `CHANGELOG.md`, then it exists in Keep a Changelog form with an "Unreleased" section listing the features merged so far.
- [ ] AC-17: Given `README.md`, then it shows how to pull and run the image (`ofc migrate`, `ofc serve`, the required settings) and how to verify a release (`gh attestation verify`, `SHA256SUMS`).
- [ ] AC-18: Given `docs/operations.md`, then its release runbook describes AC-5 to AC-12, the dry run, the human steps (environment `release`, package visibility after the first release) and how to recover from EC-1.

## Edge Cases
- EC-1: The image is pushed but creating the GitHub Release fails → the run fails; re-running it for the same tag finds the image already published with the tested digest, skips the push and creates the release.
- EC-2: A tag on a commit whose checks fail → AC-7 or AC-8 stops the run; nothing is published.
- EC-3: The scan finds a critical vulnerability without a fix → the release continues, and the notes list it.
- EC-4: A tag `v1.2`, `v1.2.3-rc.1` or `1.2.3` → the run fails at AC-6.
- EC-5: Nobody approves within GitHub's waiting limit → nothing is published; the run can be re-run.
- EC-6: A patch release of an older line (e.g. `0.1.4` after `0.2.0`) → `0.1` points at `0.1.4`, `0.2` is unchanged.
- EC-7: A `-SNAPSHOT` dependency (e.g. off-core) in a POM → AC-7 fails (the enforcer rule of `docs/stack.md`).

## Technical Requirements (optional)
- The image is built with the repository's `Dockerfile` (PROJ-2), with `GIT_COMMIT` and `APP_VERSION` set from the tag.
- A project-owned workflow, like `ci.yml`, because factory-pipelines pushes images only for deploying environments and this project has none.
- off-engine's release (its PROJ-16) is the reference for the workflow structure, without its Maven Central parts.
- A pull request opened with the workflow's `GITHUB_TOKEN` does not start other workflows, so the required checks would not run on the next-snapshot pull request (AC-11); the design solves this or the runbook (AC-18) says how the maintainer starts them.

## Open Questions
- [ ] _none_

## Product Decisions
- A tag `vX.Y.Z` on `main` starts the release; every check, the E2E tests and the scan run against the built image, and publishing waits for approval in the environment `release`, as in the off-engine. The workflow refuses to publish if that environment has no required reviewer, because GitHub would create it without protection on first use (2026-12-06).
- Published: the image with `X.Y.Z` and `X.Y` (no `latest`), `linux/amd64` only, labels, SBOM and provenance; a GitHub Release with the changelog section, the image digest, the runnable JAR and `SHA256SUMS` (2026-12-06).
- Versions are set by a script through a pull request and tagged by the maintainer; a next-snapshot pull request follows each release. This feature builds the mechanism only; the first release is the maintainer's decision (2026-12-06).
