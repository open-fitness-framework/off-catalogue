# QA Report: PROJ-14 Release: Versioned Image on GHCR (#44)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** `f3add74` (the release workflow's dry run on pull request #46, run 47784523737, and locally)

## Result
**Production-ready:** Yes, as far as it can be tested before the first tag. Everything up to the approval ran in CI; the publishing steps (push to GHCR, attestations, GitHub Release, next-snapshot PR) can only run with a real tag and the environment `release` (spec prerequisites) and are tested here through their scripts only.
- Acceptance criteria: 18 of 18 addressed; 13 shown in CI or locally, 5 only after the first release (⏳, see below)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

How it was tested:
- **CI, pull request #46:** the workflow `release` ran as a dry run (AC-14), because the PR changes it. Jobs "Mode and tag", "Release checks (Java 21)", "Release checks (Java 25)", "Image (build once, test, scan)" and "Dry run (nothing published)" passed; "Environment \"release\" requires approval", "Publish (after approval)" and "Pull request to the next -SNAPSHOT" were skipped, as intended for a dry run.
- **Locally:** `scripts/release/dry-run` (version 0.1.0 in a copy of HEAD: version check, `./mvnw -B verify`, JAR checks, reproducibility, SBOM) passed. There is no Docker daemon in the factory container, so the image part ran in CI only.
- **Script tests:** 43 unit tests (`python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests`) against a fake repository, a fake GitHub API and a fake token-protected registry; also run by the workflow's first job.

## Acceptance Criteria
- ⏳ AC-1: tags `X.Y.Z` and `X.Y`, no `latest`, labels. In CI the image had the labels `version` 0.1.0, `revision` (the commit), `source`, `licenses` Apache-2.0, `title` and `description` (checked by `test-image`). The push step uses only `X.Y.Z` and `X.Y`; `X.Y.Z` is never pushed over a different digest; `X.Y` moves only if no higher patch of the line exists (script tests). The real tags on GHCR follow with the first release.
- ⏳ AC-2: SBOM and provenance. The image was built with an SBOM (SPDX 2.3, 220 packages, extracted from the tested OCI archive) and provenance; the JAR's CycloneDX SBOM (runtime dependencies only, no test libraries) was built. The attestation steps (`actions/attest-build-provenance`, `actions/attest`) run only after approval; `gh attestation verify` after the first release.
- ⏳ AC-3: GitHub Release. The notes preview (CHANGELOG section, image reference with digest, scan findings without a fix) and `SHA256SUMS` over the JAR and both SBOMs were built in the dry run (artifact `release-0.1.0-dry-run`, run summary). Creating the release needs the tag.
- ✅ AC-4: version everywhere. `Implementation-Version` 0.1.0 in the core, server, e2e and runnable JARs; `ofc version` prints `ofc 0.1.0` (JAR) and `ofc 0.1.0 (commit <sha>)` in the image; `/health` reported version 0.1.0 and the commit; labels as in AC-1.
- ✅ AC-5: `scripts/release/prepare` sets the version and the build timestamp in all four POMs and dates the changelog section; it changes nothing for `1.2`, `1.2.3-rc.1`, `v1.2.3` or a missing section, and checks every POM before it writes any (script tests). The change goes through a normal PR (runbook).
- ✅ AC-6: tag form and `main`. `resolve-mode` refuses `v1.2`, `v1.2.3-rc.1`, `1.2.3`, `v01.2.3`, branch pushes and a tag on a commit not reachable from `origin/main`, before any build (script tests). The workflow starts on every tag, so a wrong form fails visibly.
- ✅ AC-7: checks before publishing. Every POM 0.1.0 and no SNAPSHOT anywhere, changelog section (strict for releases, a warning in this PR's dry run), `./mvnw -B verify` on Java 21 and 25, and a second build byte-identical: the same SHA-256 for `off-catalogue-core-0.1.0.jar`, `off-catalogue-server-0.1.0.jar` and `ofc.jar` in CI and locally.
- ✅ AC-8: one build, test environment, E2E, scan. The image was built once into a registry inside the job; `deploy/compose.test.yml` ran with exactly that digest; 59 E2E tests passed, none skipped (including the container tests); Trivy found no critical vulnerability with a fix.
- ⏳ AC-9: approval. The job "Publish (after approval)" is bound to the environment `release`; before it, "Environment \"release\" requires approval" stops the run if the environment is missing or has no required reviewer (script tests against a fake API: missing, only a branch policy, empty reviewer list, with a reviewer). The waiting itself needs the first tag.
- ⏳ AC-10: publishing without a rebuild. The publish step pushes the OCI archive exported from the tested registry by digest (`skopeo --preserve-digests`), checks that the archive and the pushed tags have the tested digest, then the attestations, then the GitHub Release. It cannot run without approval.
- ✅ AC-11: next snapshot. `next-snapshot 0.1.0` sets `0.1.1-SNAPSHOT` in all POMs and adds an empty "Unreleased" (script test); the job opens the PR (after the first release).
- ✅ AC-12: already released. `resolve-mode` fails if the GitHub Release or the image tag exists (fake API and registry); the publish step checks again and refuses an image tag with another digest. Nothing in the workflow deletes a tag; `X.Y.Z` is only pushed when free.
- ✅ AC-13: dry run. In CI: the JAR and its SBOM (`jar-0.1.0`), the image as an OCI archive with its SBOM (`image-0.1.0`), the scan report and the release files were kept as artifacts; no approval was requested and nothing was pushed, attested or released. A manual run uses the same jobs (`workflow_dispatch` with `dry-run`); `dry-run: false` is refused (script test).
- ✅ AC-14: this PR changed the workflow and the scripts, and the dry run ran on it. Paths: the workflow, `scripts/release/**`, `Dockerfile`, `.dockerignore`, the image launcher, every `pom.xml`, `.mvn/**`.
- ✅ AC-15: every action pinned to a commit SHA; `actionlint` passes; workflow default `contents: read`; write permissions only in `publish` (`contents`, `packages`, `attestations`, `id-token`) and `next-snapshot` (`contents`, `pull-requests`); `prepare` reads packages, the environment check reads actions.
- ✅ AC-16: `CHANGELOG.md` in Keep a Changelog form, "Unreleased" lists PROJ-1 to PROJ-9, PROJ-14 and PROJ-16.
- ✅ AC-17: `README.md`: pulling, `ofc migrate`, `ofc serve`, the required settings, `gh attestation verify` for image and JAR, `SHA256SUMS`.
- ✅ AC-18: `docs/operations.md` section 10, runbook "Release": steps AC-5 to AC-12, the dry run, the human steps (environment `release`, package visibility, Actions may open PRs), recovery from EC-1; section 11 lists the human steps.

## Edge Cases
- ✅ EC-1: re-running the failed publishing job finds `X.Y.Z` with the tested digest and skips the push (`registry publish-action` → `skip`, script test); runbook explains "Re-run failed jobs" and removing a draft release.
- ✅ EC-2: a failing check or E2E test stops the run before the environment check and the publishing job (job dependencies).
- ✅ EC-3: only critical findings with a fix fail the scan; the release notes list the ones without a fix (script test with a fixed and an unfixed CVE).
- ✅ EC-4: `v1.2`, `v1.2.3-rc.1` and `1.2.3` fail in "Mode and tag" (script tests).
- ✅ EC-5: without approval nothing after the publishing job runs; the run can be re-run (runbook).
- ✅ EC-6: `0.1.4` after `0.2.0` moves `0.1` and not `0.2`; `0.1.2` after `0.1.3` does not move `0.1` (script tests).
- ✅ EC-7: a `-SNAPSHOT` dependency version in a POM fails `check-version` (script test); the enforcer rule stays.

## Bugs
None open. Found and fixed during the build: the JAR SBOM command without `-am` needed an installed core module, which a clean CI runner lacks (now uses the reactor); the attestation steps need Docker's registry login (the push step now logs in with `docker login`, which skopeo reads too).

## Security
- No secrets: the image is pushed with the run's `GITHUB_TOKEN`, attestations use the run's OIDC token; no `secrets.` reference in the workflow.
- Nothing reaches GHCR before approval: the image lives in a registry inside the test job until then.
- No untrusted input in `run:` scripts: inputs (`version`, `dry-run`) are passed as environment variables and validated by `resolve-mode` (strict version pattern).
- The next-snapshot job keeps the checkout token only to push its branch; every other checkout uses `persist-credentials: false`.

## Automated Tests
- Unit: 43 tests of the release scripts (no network).
- CI: release dry run on PR #46 (Java 21 and 25 checks, reproducibility, image with 59 E2E tests and scan); ci and delivery as usual.

## Screenshots
None: no visible change (release automation only).
