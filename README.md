# off-catalogue

The OFF Catalogue (OFC) is the repository and discovery service of the [Open Fitness Framework (OFF)](https://github.com/open-fitness-framework/off-specification) reference implementation. It is built on the shared library [off-core](https://github.com/open-fitness-framework/off-core).

The OFC:

- **stores pinned artifacts immutably:** signed fitness reports, fitness profiles, assertion definitions, methods, schemas and evidence files. Everything is content-addressed, and the OFC serves the exact bytes it received, by id and SHA-256 digest;
- **publishes profiles and definitions:** submissions are validated, every definition a profile pins must resolve, and versions are immutable;
- **ingests reports:** it checks their structure and verifies the signature against the issuer's published keys, to keep forged reports out. It never rewrites signed payloads;
- **makes evidence findable:** search by snapshot binding, definition, issuer and purpose, plus an issuer directory. Results are candidates and include negative reports.

The OFC is not a trust authority. It makes no claims about validity or fitness. Which issuers to trust is decided by each consumer's trust policy in the [off-evaluator](https://github.com/open-fitness-framework/off-evaluator).

The first version covers the OFF core: a REST API, public reading and writing for authenticated publishers.

**Status:** in development; the features built so far are listed in the [changelog](CHANGELOG.md). See the [briefing](docs/briefing.md) for the planned scope.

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
