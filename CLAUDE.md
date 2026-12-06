# Project Map

This project runs through the **Software Factory**. off-catalogue is the OFF Catalogue (OFC): the repository and discovery service of the Open Fitness Framework, a Java service with a REST API and read-only pages, delivered as an OCI image. It is not deployed from this repo.

## Workflow
1. `/init`: once at the start (done). Briefing → vision (`docs/PRD.md`), stack (`docs/stack.md`), API and page guide (`docs/design-system.md`), operations (`docs/operations.md`), feature map (`features/INDEX.md`), skeleton.
2. `/write-spec PROJ-X`: write the spec for a feature in an interview → `features/PROJ-X-name/spec.md`. The spec is the contract.
3. `/to-factory PROJ-X`: hand over to the factory. The factory builds, tests and opens a pull request.
4. Review and merge the pull request.

## Where things are
- `docs/briefing.md`: starting point and scope
- `docs/PRD.md`: vision, goals, constraints, performance targets
- `docs/stack.md`: technical decisions and conventions (binding for the factory)
- `docs/design-system.md`: API, log and command guide, and the page design (styled after open-fitness-framework.org)
- `docs/operations.md`: what this project delivers, the state, secrets and health components the combined deployment needs, deviations
- `features/`: feature map and per feature `spec.md` (you), `design.md` + `qa-report.md` (factory)
- `.factory/setup.json`: how to install and check; `.factory/Dockerfile`: adds the JDK to the factory job image
- Specification: https://github.com/open-fitness-framework/off-specification (tracks `0.3-draft`); shared library: https://github.com/open-fitness-framework/off-core

## Rules
- Spec first, then implementation. No feature without `spec.md`.
- `./mvnw -B verify` must be green (enforcer, format, Error Prone + NullAway, tests, coverage).
- The core (`off-catalogue-core`) knows no HTTP. Bytes are stored and served exactly as received.
- The OFC is never a trust authority: no API field, log event or page says or implies validity, trust or fitness.
- Every query on the report tables needs an index and an `EXPLAIN` test (1M-report target). No tokens, request bodies or keys in logs. Spec ambiguities become issues on the specification repo.
- Commits: `type(PROJ-X): description`, in English.
