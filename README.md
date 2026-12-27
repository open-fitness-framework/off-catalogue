# off-catalogue

The OFF Catalogue (OFC) is the repository and discovery service of the [Open Fitness Framework (OFF)](https://github.com/open-fitness-framework/off-specification) reference implementation. It is built on the shared library [off-core](https://github.com/open-fitness-framework/off-core).

The OFC:

- **stores pinned artifacts immutably:** signed fitness reports, fitness profiles, assertion definitions, methods, schemas and evidence files. Everything is content-addressed, and the OFC serves the exact bytes it received, by id and SHA-256 digest;
- **publishes profiles and definitions:** submissions are validated, every definition a profile pins must resolve, and versions are immutable;
- **ingests reports:** it checks their structure and verifies the signature against the issuer's published keys, to keep forged reports out. It never rewrites signed payloads;
- **makes evidence findable:** search by snapshot binding, definition, issuer and purpose, plus an issuer directory. Results are candidates and include negative reports.

The OFC is not a trust authority. It makes no claims about validity or fitness. Which issuers to trust is decided by each consumer's trust policy in the [off-evaluator](https://github.com/open-fitness-framework/off-evaluator).

The first version covers the OFF core: a REST API, public reading and writing for authenticated publishers.

**Status:** released. The first version covers the core of specification `0.3-draft`; its images and JARs are on the [releases page](https://github.com/open-fitness-framework/off-catalogue/releases), and the [changelog](CHANGELOG.md) lists what each version contains.

## Pull and run the image

Releases are published as one `linux/amd64` image on GHCR, tagged with the version `X.Y.Z` (never moves) and `X.Y` (the highest released patch of that line). There is no `latest` tag; pin a version, or better its digest from the [GitHub Release](https://github.com/open-fitness-framework/off-catalogue/releases):

```sh
docker pull ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z
docker run --rm ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z ofc version
```

The OFC needs PostgreSQL and an S3-compatible bucket (or a directory for the filesystem store). Secrets are read from mounted files, never from environment variables. The required settings:

| Setting | Meaning |
|---|---|
| `OFC_DATABASE_URL` | JDBC URL without credentials, e.g. `jdbc:postgresql://db:5432/ofc` |
| `OFC_DATABASE_USER` | database user |
| `OFC_DATABASE_PASSWORD_FILE` | file with the database password |
| `OFC_BLOB_STORE` | `s3` or `file` |
| `OFC_S3_ENDPOINT`, `OFC_S3_REGION`, `OFC_S3_BUCKET`, `OFC_S3_ACCESS_KEY_ID`, `OFC_S3_PATH_STYLE` | the bucket (`s3` only; `OFC_S3_ENDPOINT` empty for AWS, `OFC_S3_PATH_STYLE=true` for MinIO) |
| `OFC_S3_SECRET_ACCESS_KEY_FILE` | file with the S3 secret access key (`s3` only) |
| `OFC_BLOB_DIR` | the blob directory (`file` only) |
| `HEALTH_TOKEN_FILE` | file with the token for `/health` |

Optional: `PORT` (default `8080`), `OFC_PUBLIC_BASE_URL`, the gateway (`OFC_GATEWAY_ISSUER`, `OFC_GATEWAY_AUDIENCE`, `OFC_GATEWAY_JWKS_URL`; without it the write endpoints are off and reads are public) and the limits. Every setting is described in [`docs/operations.md`](docs/operations.md), section 6.

First apply the database migrations, then start the server, both from the same image:

```sh
docker run --rm --env-file ofc.env -v /srv/ofc/secrets:/run/secrets:ro \
  ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z ofc migrate
docker run -d --name ofc -p 8080:8080 --env-file ofc.env -v /srv/ofc/secrets:/run/secrets:ro \
  ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z ofc serve
curl -fsS http://localhost:8080/readyz
```

Here `ofc.env` holds the settings above, with the `…_FILE` settings pointing into `/run/secrets`. Run `ofc migrate` from the new image before switching `ofc serve` to it. A complete example with PostgreSQL and MinIO is the test environment [`deploy/compose.test.yml`](deploy/compose.test.yml) (test values only).

The runnable JAR `ofc-X.Y.Z.jar` of each GitHub Release runs the same commands with Java 21 or later: `java -jar ofc-X.Y.Z.jar serve`.

## Pages and DCAT view

Besides the API, the OFC serves read-only pages for people, with no login, no cookies and no JavaScript: `/` (what the OFC is and a report search by snapshot), `/profiles`, `/definitions`, `/issuers` and `/reports` with their detail pages, and `/digests/<hex>` for any other held artifact. They show what the API returns, as candidates; they make no claims about validity, trust or fitness. `GET /dcat` describes the catalogue and its API in DCAT 3 for data portals (JSON-LD, or Turtle with `Accept: text/turtle`).

Optional operator details appear in the page footer and, except the legal notice and privacy links, in the DCAT view:

| Setting | Meaning |
|---|---|
| `OFC_OPERATOR_NAME` | who operates the deployment, at most 200 characters |
| `OFC_OPERATOR_URL` | the operator's web site, an absolute `http(s)` URL |
| `OFC_CONTACT_EMAIL` | a contact e-mail address |
| `OFC_LEGAL_NOTICE_URL` | the legal notice, an absolute `http(s)` URL |
| `OFC_PRIVACY_URL` | the privacy statement, an absolute `http(s)` URL |

An unset value shows nothing; an invalid one stops `ofc serve` with exit code `2`. With `OFC_PUBLIC_BASE_URL` set, the links of the pages and the URLs of the DCAT view are absolute.

## Example environment: the specification's examples

`deploy/compose.examples.yml` starts an OFC that already holds the core worked examples of the [OFF specification](https://github.com/open-fitness-framework/off-specification) (`spec/0.3/examples/` at commit `6caf96d`, vendored unchanged in [`vendor/off-specification/`](vendor/off-specification/SOURCE.md)), for the OVA's tests and for demos. From a checkout of this repository, with an OFC image:

```sh
IMAGE=ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z \
  docker compose -f deploy/compose.examples.yml up -d
docker compose -f deploy/compose.examples.yml logs -f loader   # ends with "loader: done: …"
curl -fsS http://localhost:8080/v1/profiles
```

The one-off `loader` exits `0` once everything is published; then the OFC answers on `http://localhost:8080`. If port `8080` is taken, set `OFC_EXAMPLES_PORT` (e.g. `OFC_EXAMPLES_PORT=8180`). Running the loader again is safe (every answer is an identical re-submission): `docker compose -f deploy/compose.examples.yml run --rm loader`. Stop and remove everything with `docker compose -f deploy/compose.examples.yml down -v`.

It holds 12 assertion definitions, 3 profiles and 7 reports of 6 issuers, from three examples with six documented requests:

| Example | Documented requests (`vendor/off-specification/examples/…`) |
|---|---|
| Appendix A: building heights for 3D city modelling | `appendix-a/request.json` |
| Guide "Checking INSPIRE conformity of a road network" | `inspire-road-network/requests/2026-03-23-geobasis-tn-ro.json`, `…/2026-05-15-geobasis-tn-ro.json` |
| Guide "Selecting orthoimagery for tree-vitality training data" | `tree-vitality-orthoimagery/requests/2026-11-16-a.json`, `…/2026-11-16-b.json`, `…/2026-11-27-a.json` |

Next to the OFC, PostgreSQL and MinIO it runs an issuer host that serves each example issuer's public key at its issuer URI (e.g. `https://validator.example/issuer`) over HTTPS with a certificate of a throwaway test CA, and a test gateway whose key is generated at every start. The reports are signed when they are loaded, with the specification's published `TEST-ONLY` keys and deterministic signatures (RFC 6979), so they have exactly the digests the requests pin.

**For testing only.** The keys are public test keys and the gateway hands out publisher tokens to anything on the environment's network: never put real data into this environment and never expose it.

A request builder finds a request's inputs like this: the profile with `GET /v1/profiles?purpose=…`, its definitions with `GET /v1/artifacts/resolve?id=…&digest=…`, the reports with `GET /v1/reports?assetId=…` (keeping those whose `validFrom` is at or before the request's `evaluatedAt`) and `GET /v1/reports?snapshotId=…&profile=…&profileDigest=…`. The examples refer to reports and profiles by location ids such as `https://geoqa.example/reports/2026-0311.jwt` or `https://profiles.example.org/building-heights/1.0.0.json`, while the OFC holds documents under their own `id` (the credential `id`, the profile `id`). Resolvers therefore fetch such report and profile refs **by digest**: `GET /artifacts/sha256/<digest>`. Definition refs use the definition `id` and resolve by id and digest. The OFC lists reports as candidates; what an evaluator makes of them is decided by its own trust policy.

## Verify a release

Every release has build provenance and SBOM attestations, made by the release workflow of this repository. Verify them with the [GitHub CLI](https://cli.github.com/):

```sh
# the image (provenance; add --predicate-type https://spdx.dev/Document/v2.3 for the SBOM)
gh attestation verify oci://ghcr.io/open-fitness-framework/off-catalogue:X.Y.Z \
  --repo open-fitness-framework/off-catalogue

# the runnable JAR (provenance; add --predicate-type https://cyclonedx.org/bom for the SBOM)
gh attestation verify ofc-X.Y.Z.jar --repo open-fitness-framework/off-catalogue
```

Check the downloaded files of the GitHub Release against `SHA256SUMS`, which covers every attached file:

```sh
sha256sum -c SHA256SUMS
```

The image digest in the release notes is the digest that ran the release's E2E tests and image scan; `docker pull ghcr.io/open-fitness-framework/off-catalogue@<digest>` gets exactly that image. How releases are made: [`docs/operations.md`](docs/operations.md), runbook "Release".
