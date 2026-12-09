# PROJ-17: Release on the Shared Release Component

**Status:** Planned
**Created:** 2026-12-08
**Revised:** 2026-12-09: the publish stage gets the GitHub App secrets by name (AC-1, technical requirements); changed items are marked

## Dependencies
- PROJ-14 (release: workflow, image test, published artifacts; its spec is amended by this feature)
- PROJ-10 (performance run at 1M reports: the gate between build and approval)
- External: the release component `java-release` of factory-pipelines **v0.4.0** (`.github/workflows/java-release-build.yml`, `java-release-publish.yml`, `schema/release.schema.json`, `templates/java-release-prepare.sh`; docs `java-release/README.md`, plan `java-release/MIGRATION-OFF.md`, section "off-catalogue")

## Prerequisites (human)
Needed before the first rehearsal after the merge, not for building this feature (the pull request's dry run needs none of them):
- [ ] Tag ruleset: target tags `refs/tags/v*`, "Restrict updates" and "Restrict deletions", **no bypass** (Settings → Rules → Rulesets). Without it the first job only warns.
- [ ] Optional, for the next-snapshot pull request: a GitHub App of the organisation with `contents: write` and `pull-requests: write`, installed for this repository, and the secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` as organisation or repository secrets (not in the environment `release`). Without them the pull request is opened with the workflow token as today.
- The environment `release` stays as it is (required reviewer, deployments limited to tags `v*`).

## User Stories
- As the maintainer I want off-catalogue's release to run on the release component shared by the OFF projects so that a fix made there (like the two that broke v0.1.0) reaches every project, and this repository keeps only what is its own: the image test and the performance gate.
- As the maintainer I want a publish rehearsal on a tag `vX.Y.Z-rc.N` so that the environment, the GHCR rights, the attestations, the GitHub Release and the snapshot pull request are proven before the next real version, without publishing that version.
- As the combined deployment I want the published image, its tags, labels, attestations and the GitHub Release files unchanged so that nothing changes for me.
- As the maintainer I want the next-snapshot pull request to run its checks on its own once the GitHub App exists, without closing and reopening it.

## Out of Scope
- Changes to the component itself; problems found in it become issues or pull requests in factory-pipelines
- Maven Central and `linux/arm64` (unchanged: nothing is published there, one platform)
- The component's own log and summary texts, which are German (factory-pipelines convention); the texts it writes into this repository (release notes, snapshot pull request) are English
- Unit tests for `scripts/release/test-image`: it has none today; it runs against the built image in every dry run, rehearsal and release
- The JDK matrix in `ci.yml` (Java 21 runs twice per pull request, once there and once in the delivery checks): a separate change
- The human prerequisites above, and cutting any tag: the rehearsal `v0.1.2-rc.1` (or the next version) after the merge is the maintainer's call
- off-core and off-engine, which move onto the component in their own features

## Acceptance Criteria

**Release workflow**
- [ ] AC-1: Given `.github/workflows/release.yml`, then it consists of the build stage `thorsten-reitz/factory-pipelines/.github/workflows/java-release-build.yml@v0.4.0`, the performance gate `./.github/workflows/performance.yml` called with the build stage's image artifact and digest, and the publish stage `java-release-publish.yml@v0.4.0` (same version as the build stage), which needs both, gets the build stage's result and the secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` by name, and does not run in a dry run. _(changed 2026-12-09)_
- [ ] AC-2: Given the workflow, then it starts on every tag (so that a wrong tag form fails visibly), on a manual run with the inputs `dry-run` (default on) and `version`, and on pull requests that change `.github/workflows/release.yml`, `.factory/release.json`, `scripts/release/**`, `Dockerfile`, `.dockerignore`, `off-catalogue-server/src/main/docker/**`, a `pom.xml` or `.mvn/**`; a pull request that changes only `CHANGELOG.md` does not start it. A newer push to a pull request cancels its running dry run; releases and manual runs always finish.
- [ ] AC-3: Given the workflow, then the default permission is `contents: read`; the build stage gets `contents: read`, `id-token: write` (to identify the component version), `actions: read` and `packages: read`; the publish stage gets `contents: write`, `packages: write`, `attestations: write`, `id-token: write` and `pull-requests: write`; the performance gate only reads. `actionlint` passes.
- [ ] AC-4: Given a tag `vX.Y.Z` or `vX.Y.Z-rc.N`, then the performance run (PROJ-10) measures exactly the image the build stage tested, and the publish stage waits for approval only after the build stage and the performance run have passed; if either fails, nothing is published. Given a manual dry run, then the performance run runs and nothing is published. Given a pull request, then the performance run does not run (PROJ-14 AC-14).

**Configuration**
- [ ] AC-5: Given `.factory/release.json`, then it is valid against `schema/release.schema.json` of factory-pipelines v0.4.0 and configures: name `off-catalogue`; checks on Java 21 and 25; a reproducible second build of all modules; the version check of the JARs of `off-catalogue-core`, `off-catalogue-server` and `off-catalogue-e2e`; the runnable JAR `off-catalogue-server/target/ofc.jar`, published as `ofc-X.Y.Z.jar`, whose `version` command must print `ofc X.Y.Z` followed by ` (` or `,`, with its CycloneDX SBOM; the image `ghcr.io/open-fitness-framework/off-catalogue`, tested with `scripts/release/test-image` after a Maven install. Everything else keeps the component's defaults (environment `release`, `linux/amd64`, scan, `X.Y` tag, rehearsal image `off-catalogue-rehearsal`, `CHANGELOG.md`, snapshot commit message `chore(release): prepare the next development version X.Y.Z+1-SNAPSHOT`).
- [ ] AC-6: Given `.factory/setup.json`, then a check `release-config` validates `.factory/release.json` against the schema of the same factory-pipelines version that `release.yml` calls, and fails for an invalid configuration (e.g. an unknown key).

**What a release publishes (unchanged)**
- [ ] AC-7: Given a release `X.Y.Z`, then it publishes what PROJ-14 AC-1 to AC-4 describe: `ghcr.io/open-fitness-framework/off-catalogue` with `X.Y.Z` and `X.Y` (only the highest released patch of that line), never `latest`, the OCI labels `version`, `revision`, `source`, `licenses`, `title`, `description`; provenance and SBOM attestations for the image and `ofc-X.Y.Z.jar`; the GitHub Release `vX.Y.Z` titled `off-catalogue X.Y.Z` with the `CHANGELOG.md` section and the image reference with digest as notes, and exactly the files `ofc-X.Y.Z.jar`, `ofc-X.Y.Z.cdx.json`, `off-catalogue-X.Y.Z-image.spdx.json` and `SHA256SUMS` over them.
- [ ] AC-8: Given the image built in the build stage, then `scripts/release/test-image` runs against it by digest (labels `title`, `description`, `licenses`; `ofc version` in the image; `deploy/compose.test.yml` with exactly that image; `/health` with version and commit; the E2E tests), and the component additionally checks the labels `version`, `revision` and `source`; a failing test or a critical vulnerability with a fix stops the run, and nothing is published.

**Rehearsal**
- [ ] AC-9: Given a tag `vX.Y.Z-rc.N` on a commit of `main`, then the run is a rehearsal of version `X.Y.Z-rc.N`: the same checks, image test and performance gate as a release; after approval the image is pushed only to `ghcr.io/open-fitness-framework/off-catalogue-rehearsal` with the tag `X.Y.Z-rc.N` (no `X.Y` tag, nothing under `off-catalogue`), the GitHub Release `vX.Y.Z-rc.N` is created as a pre-release marked as a rehearsal, and the next-snapshot change is computed and shown but no branch or pull request is pushed. The rehearsal image and pre-release stay.
- [ ] AC-10: Given any other tag form (`v1.2`, `1.2.3`, `v1.2.3-beta.1`) or a tag on a commit not on `main`, then the run fails in its first job, before anything is built.

**Scripts**
- [ ] AC-11: Given `scripts/release/`, then it contains only `prepare` and `test-image`; `changelog-section`, `check-environment`, `check-jars`, `check-reproducible`, `check-version`, `dry-run`, `image-sbom`, `next-snapshot`, `registry`, `registry_lib.py`, `release-notes`, `resolve-mode`, `set-version`, `release_lib.py` and `scripts/release/tests/` are removed, and no file of the repository refers to a removed script.
- [ ] AC-12: Given `scripts/release/prepare X.Y.Z [--date YYYY-MM-DD]` on a branch, then it runs the component's preparation at exactly the factory-pipelines version that `release.yml` calls: `## [Unreleased]` with entries becomes `## [X.Y.Z] - <date>` (or an existing `## [X.Y.Z]` gets the date), every POM gets `X.Y.Z` and `project.build.outputTimestamp` the date. It fails without changing anything if the version is not `MAJOR.MINOR.PATCH` or there is nothing to release. Its comments and messages are English.

**Performance gate**
- [ ] AC-13: Given the build stage's image artifact (`image-oci.tar` with the reference `image`, and the file `digest`), then `performance.yml` checks that `digest` equals the digest it was given, loads the archive into its job registry and measures the image by that digest. A manual start on a branch still builds the image from that branch.

**Delivery pipeline**
- [ ] AC-14: Given `.github/workflows/delivery.yml`, then it calls `delivery.yml@v0.4.0`, grants `actions: read` in addition to today's permissions, and has no `paths-ignore`; the `delivery-config` check validates against the v0.4.0 schema.
- [ ] AC-15: Given `.factory/setup.json`, then it has `"docs": {"except": ["docs/operations.md"]}`, so that a pull request changing only documentation (`docs/**`, `features/**`, `*.md`) skips the delivery checks while they still report success, and a change to `docs/operations.md` (read by tests) runs them.

**Documentation**
- [ ] AC-16: Given `docs/operations.md`, then the runbook "Release" refers to `java-release/README.md` of factory-pipelines v0.4.0 for the general flow and describes only what is specific to this project: what a release publishes, the image test, the performance gate, preparing with `scripts/release/prepare`, a **rehearsal** `vX.Y.Z-rc.N` before the next real release, **"Re-run failed jobs"** (never "Re-run all jobs" or a new tag) after a failure after the approval, the next-snapshot pull request (its checks start on their own once the GitHub App secrets exist; otherwise close and reopen it), making the package public after the first release, and never moving or deleting a tag. The one-time steps list the tag ruleset and the GitHub App; the deviation table names factory-pipelines v0.4.0.
- [ ] AC-17: Given `features/PROJ-14-release/spec.md`, then the criteria whose behaviour changes are amended in place with their IDs kept and a dated product decision referring to PROJ-17: AC-5 (preparation from `## [Unreleased]`), AC-6, EC-4 and Out of Scope (an `-rc.N` tag is a rehearsal), AC-9 (the environment is checked in the first job), AC-11 (the snapshot pull request's checks start with the GitHub App), AC-12 (registry reads via skopeo; a read error is an error, not "unpublished"; GHCR "denied" counts as unpublished only after a 404 from the GitHub Packages API), AC-14 (paths, `.factory/release.json`), AC-15 (permissions), EC-1 (a draft release of a failed attempt is replaced).
- [ ] AC-18: Given `CHANGELOG.md`, then `## [Unreleased]` lists this change, and its introduction describes the new preparation (the entries under Unreleased become the version's section).

**Proof on the pull request**
- [ ] AC-19: Given the pull request with this feature, then its CI is green and its release dry run is green: checks on Java 21 and 25, the reproducible build, the image test and the scan pass, and the run summary lists `ofc-0.1.2.jar`, `ofc-0.1.2.cdx.json` and `off-catalogue-0.1.2-image.spdx.json` in `SHA256SUMS` (version from the POM without `-SNAPSHOT`).

## Edge Cases
- EC-1: The run fails after the approval (e.g. creating the GitHub Release) → "Re-run failed jobs" in the same run within 7 days, approve again: an image tag with the tested digest is skipped, a draft release of the failed attempt is replaced. "Re-run all jobs" builds a new digest and stops at "already published".
- EC-2: `X.Y.Z` already exists on GHCR with another digest → the publish stage fails; nothing is overwritten.
- EC-3: The performance gate fails in a release or rehearsal → nothing is published; after a cold-start budget miss "Re-run failed jobs" repeats the gate with the same image (PROJ-10 runbook), otherwise fix on `main` and tag the next patch (or the next `-rc.N`).
- EC-4: The first rehearsal pushes to `off-catalogue-rehearsal`, which does not exist yet, and GHCR answers "denied" → the GitHub Packages API answers 404, so it counts as unpublished and the push creates the package (private, like every new package).
- EC-5: A registry read fails for another reason (network, 5xx, 401) → the run fails after retries; it never treats the version as unpublished.
- EC-6: The GitHub App secrets are missing → the next-snapshot pull request is opened with the workflow token and says to close and reopen it; this needs "Allow GitHub Actions to create and approve pull requests".
- EC-7: No tag ruleset, or one with a bypass → a warning in the first job; the run continues.
- EC-8: A dry run of a POM version without a `CHANGELOG.md` section → a warning; the notes preview uses `## [Unreleased]`.
- EC-9: The build and publish stages are called with different factory-pipelines versions → the publish stage stops before publishing.

## Technical Requirements (optional)
- The configuration follows the draft of `java-release/MIGRATION-OFF.md` (v0.4.0), section "off-catalogue", including `build.reproducible` `./mvnw -B -q -DskipTests -Djacoco.skip=true package` and the `jar.sbom` command `./mvnw -B -q -pl off-catalogue-server -am org.cyclonedx:cyclonedx-maven-plugin:makeBom` with `off-catalogue-server/target/ofc-sbom.json`.
- `scripts/release/prepare` follows `templates/java-release-prepare.sh` of v0.4.0; only its comments and messages are translated.
- Secrets reach the component only by name: `secrets: inherit` passes secrets only to reusable workflows in the same organisation or enterprise, and factory-pipelines belongs to another account. The build stage takes none. _(changed 2026-12-09)_
- Bumping factory-pipelines later changes `release.yml` (both stages), `delivery.yml`, and the schema URLs of the `delivery-config` and `release-config` checks together.

## Open Questions
- [ ] _none_

## Product Decisions
- off-catalogue's release moves onto the shared component of factory-pipelines v0.4.0, first of the OFF repositories, because it publishes nothing to Maven Central and has the only gate; it calls the two stages itself with the performance gate in between (2026-12-08).
- Rehearsal tags `vX.Y.Z-rc.N` are allowed; the rehearsal image and the pre-release stay, marked as rehearsals, instead of being deleted by hand (2026-12-08).
- The reproducible second build covers all modules, so that the E2E JAR keeps its version check (2026-12-08).
- Pull requests that only change `CHANGELOG.md` do not run the release dry run; version-preparation pull requests still do, because they change the POMs (2026-12-08).
- A `release-config` check validates `.factory/release.json` on every CI run and factory build, like `delivery-config` (2026-12-08).
- `scripts/release/test-image` stays project code: the component calls it as the image test (2026-12-08).
