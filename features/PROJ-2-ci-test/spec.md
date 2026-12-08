# PROJ-2: CI and Test Environment

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-06
**Revised:** 2026-12-08: one workflow, the delivery pipeline runs the checks on Java 21 and 25 (see Product Decisions); changed items are marked

## Dependencies
- PROJ-1 (Conventions check)

## Prerequisites (human)
- [x] GitHub Actions is allowed in the repo, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [x] GitHub Packages (GHCR) is not blocked for the repo or organization
- [x] Dependabot alerts and security updates are on (Settings → Code security)

## User Stories
- As the project owner I want every pull request to run all quality gates on Java 21 and 25, the image build and E2E tests against exactly the built image automatically so that I only merge tested changes.
- As the factory I want CI to run the same checks as `factory-verify` so that green locally and green in CI mean the same.
- As the combined deployment project I want a tested image that runs as `ofc migrate` and `ofc serve` so that I can deploy it without building anything myself.
- As a maintainer I want dependency updates as pull requests so that vulnerable libraries are replaced quickly.

## Out of Scope
- The full health standard with `/health` and components (PROJ-3); only a minimal `/livez` and `/readyz` here, because the test environment checks them
- Catalogue features (PROJ-4 onwards); `ofc serve` is a skeleton here
- The `performance` job with 1 million reports (PROJ-10)
- Releasing a versioned image tag (PROJ-14)
- Deploying anywhere (combined deployment project)

## Acceptance Criteria
- [ ] AC-1: Given a pull request is opened or updated, or a push to `main` happens, when GitHub starts the workflows, then `.github/workflows/delivery.yml` runs every check of `.factory/setup.json`, including `./mvnw -B verify`, once on Java 21 (from `.java-version`) and once on Java 25 (Temurin, `java_versions`), and no other workflow builds the project again. _(changed 2026-12-08)_
- [ ] AC-2: Given a pull request is opened or updated, when GitHub starts the workflows, then `.github/workflows/delivery.yml` runs automatically with config validation, all checks from `.factory/setup.json`, the image build and the test environment, and the run on this spec's PR is green.
- [ ] AC-3: Given a change that breaks formatting or introduces an Error Prone or NullAway finding, when CI runs, then it fails and the job summary names the failing gate; every check is shown with its result, not just the first red one.
- [ ] AC-4: Given the repo, when `hadolint --failure-threshold error Dockerfile` runs, then it reports no error; the image is based on Eclipse Temurin 21 JRE, runs as a non-root user, accepts the build arguments `GIT_COMMIT` and `APP_VERSION`, sizes the heap with `-XX:MaxRAMPercentage`, has the default command `ofc serve` and also runs `ofc migrate`.
- [ ] AC-5: Given the test environment from `deploy/compose.test.yml` runs with the built image (PostgreSQL, MinIO with a test bucket, the `migrate` service running `ofc migrate`, then the OFC running `ofc serve` with a 512 MB memory limit), when `/livez` and `/readyz` are requested, then both answer with HTTP 200.
- [ ] AC-6: Given the OFC runs but PostgreSQL is unreachable, when `/livez` and `/readyz` are requested, then `/livez` answers 200 and `/readyz` answers 503.
- [ ] AC-7: Given an integration test in `off-catalogue-core` that starts embedded PostgreSQL and applies the Flyway migrations, then it passes both in `factory-verify` (job container without Docker) and in CI.
- [ ] AC-8: Given the test environment runs, when CI runs the `e2e` command from `.factory/setup.json` with `BASE_URL`, then at least one E2E test in `off-catalogue-e2e` passes: `/openapi.json` is served and is a valid OpenAPI 3.1 document.
- [ ] AC-9: Given `factory-verify` runs, then `.factory/setup.json` contains the checks `delivery-config`, `workflows`, `dockerfile` and `compose-test` and all of them are green.
- [ ] AC-10: Given `.github/dependabot.yml`, then Dependabot opens weekly update PRs for Maven (all modules), GitHub Actions and Docker.
- [ ] AC-11: Given the project-owned workflows (`release.yml`, `performance.yml`), then every third-party action they use directly is pinned to a full commit SHA (with the version as a comment), and their default permission is `contents: read`; factory-pipelines, the maintainer's own, is called by its release tag. _(changed 2026-12-08)_
- [ ] AC-12: Given a change that touches only `docs/**`, `features/**` or `*.md` files in the repository root, other than `docs/operations.md` (read by tests), then the delivery pipeline skips its checks and still reports success (`docs` in `.factory/setup.json`, PROJ-17), while the required checks (commit messages, secret scan) still run. _(changed 2026-12-08)_
- [ ] AC-13: Given a push to `main`, when the workflows run, then they build and test the image and deploy nothing, because `.factory/delivery.json` has no `staging` or `production` environment. _(after merge)_
- [ ] AC-14: Given the repo, then neither the workflows nor `deploy/compose.test.yml` nor the `Dockerfile` nor any fixture contain secrets other than recognizable test values (e.g. `test-health-token`, MinIO credentials marked as test-only, keys generated at test time).

## Edge Cases
- EC-1: The stack is not Node → `e2e` runs the Maven module `off-catalogue-e2e` against `BASE_URL` (failsafe), the image is built from the runnable JAR of `off-catalogue-server`.
- EC-2: A check fails only on Java 25 (e.g. a deprecation turned into an error by `-Werror`) → fix it so that both versions are green; never drop Java 25 from `java_versions` to get green. _(changed 2026-12-08)_
- EC-3: The pipeline's checks and E2E steps run on the runner itself → factory-pipelines v0.3.2 sets up Temurin from `.java-version` (`21`, in the repo since `/init`) because `pom.xml` exists; no JDK selection of our own in `.factory/setup.json`.
- EC-4: Embedded PostgreSQL cannot start in the factory's job container (e.g. a missing system library or locale) → add what is missing to `.factory/Dockerfile`; never skip the database tests outside CI.
- EC-5: MinIO is not ready when the OFC starts → the OFC still starts (the S3 client is created on first use), and `/readyz` does not depend on MinIO before PROJ-4.
- EC-6: A Dependabot PR breaks the build → CI is red on that PR, and it is not merged automatically.

## Technical Requirements (optional)
- Caller workflow `.github/workflows/delivery.yml`, already pinned to factory-pipelines v0.3.2 by `/init`: enable the triggers `pull_request` and `push` (branch `main`) with the `paths-ignore` of AC-12, change nothing else.
- `deploy/compose.test.yml` from `factory-pipelines/templates/compose.test.yml` (v0.3.2), `.dockerignore` from `templates/dockerignore`. Services: `db` (PostgreSQL, pinned major version), `s3` (MinIO, pinned) with a one-off step that creates the test bucket, `migrate` (`ofc migrate`), and the OFC (`ofc serve`, `mem_limit: 512m`). In the test environment the OFC is reachable at `environments.test.url` (`http://localhost:8080`).
- `ofc serve` skeleton: Javalin on `0.0.0.0:$PORT` (default 8080), `/livez`, `/readyz` (database connection), `/openapi.json` (a first `openapi.yaml` with these endpoints). `ofc migrate`: Flyway with a first migration.
- No project-owned `ci.yml` (removed 2026-12-08): `delivery.yml` passes `java_versions: "21 25"`, so the pipeline runs the checks on Java 25 in a job of its own. `.factory/setup.json` has `format` and `build` (`./mvnw -B verify`) as its Maven checks, no `lint` or `test` beside them. _(changed 2026-12-08)_
- Test configuration for the services only through environment variables and files with test values.

## Open Questions
- [ ] _none_

## Product Decisions
- A minimal `/livez` and `/readyz` are built here already, because the pipeline's test environment checks them. PROJ-3 builds the full standard (2026-12-06).
- ~~Two workflows: the factory-pipelines caller for image, test environment and E2E, and a project-owned `ci.yml` for the Java 21/25 matrix, which factory-pipelines does not offer: it sets up only the minimum JDK from `.java-version` (2026-12-06).~~ Superseded on 2026-12-08, see below.
- Dependabot instead of Renovate, as in off-core and off-engine: no GitHub App needed (2026-12-06).
- Embedded PostgreSQL for unit and integration tests, so they run in the factory without Docker; a real PostgreSQL and MinIO only in the CI test environment (2026-12-06).
- MinIO is started here already, so PROJ-4 only adds the blob store code (2026-12-06).
- One workflow: factory-pipelines v0.4.0 runs further JDKs itself (`java_versions`), so `ci.yml` is removed and `.factory/setup.json` drops `lint` and `test`, which `./mvnw -B verify` already covers (software-factory Java pack). Before, every pull request built and tested Java 21 three times. The JaCoCo HTML reports are no longer kept as workflow artifacts; the coverage gate stays in `verify` (2026-12-08).
