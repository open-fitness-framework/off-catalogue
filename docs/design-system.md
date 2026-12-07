# Design System: API, Output and Pages

> Decided with `/init` on 2026-12-06. The OFC has an HTTP API, a few operator commands and read-only web pages. The factory follows this guide for every endpoint, every log event, every command and every page. The pages are styled after [open-fitness-framework.org](https://www.open-fitness-framework.org/).

## Principles

1. **Strict and explicit.** Every rule of the specification is enforced, and every rejection is reported with a code and a location. Nothing is fixed up silently.
2. **The bytes are the artifact.** What was submitted is stored and served byte for byte. Parsed views exist for validation, indexing and reading, never as a replacement.
3. **The specification is the vocabulary.** Type, field and code names are the specification's names. No synonyms, no abbreviations of our own.
4. **Small surface.** Only what publishers, evaluators and readers need is exposed.
5. **Candidates, never verdicts.** Nothing in the API, the logs or the pages says or implies "verified", "valid", "trusted" or "fit". Search results are candidates, negative reports included.

## HTTP API

- **Contract:** the hand-written OpenAPI 3.1 document, served at `/openapi.json`. An endpoint that is not in it does not exist.
- **Paths:** API resources under `/v1/`. Artifact bytes have permanent, unversioned URLs: `GET /artifacts/sha256/{hex}`. Reports and evidence `href`s point to them, so they never change. Resolution by id + digest (`ArtifactRef`) is a `/v1/` endpoint.
- **Artifact responses:**
  - `Content-Type` as recorded at publication;
  - `ETag` and `Repr-Digest` (RFC 9530) with the SHA-256 digest;
  - `Cache-Control: public, max-age=31536000, immutable`;
  - `X-Content-Type-Options: nosniff`;
  - `Content-Security-Policy: sandbox; default-src 'none'`, so uploaded HTML or SVG can never run on the OFC's origin.
- **Retrieval results:**
  - a digest the OFC does not hold → `404`, never another version;
  - a legally deleted artifact → `410` with a problem code;
  - a withdrawn artifact → still `200`.
- **Writes:**
  - `POST` → `201 Created` with `Location`;
  - re-submitting identical bytes is idempotent → `200` with the existing resource;
  - the same id and version with different bytes → `409`;
  - an id owned by another publisher → `403`;
  - missing or invalid gateway token → `401`; write endpoints switched off without a gateway → `503`.
- **Errors:** RFC 9457 `application/problem+json` with `type`, `title`, `status`, a stable `code` and, for invalid input, `violations` (`code`, JSON Pointer `pointer`, English `message`). off-core violation codes are passed through unchanged. Retryable errors (for example an unreachable issuer JWKS) are `503` with `Retry-After` and their own code. Error text never contains file paths, internal host names, tokens or request bodies.
- **Codes of our own:** `UPPER_SNAKE_CASE`, one enum per module, documented in the OpenAPI document.
- **Pagination:** keyset only. `limit` (default 100, maximum 1000) and an opaque `cursor`. The next page is given as a `Link: <…>; rel="next"` header and a `next` field. No total counts; a stable sort order per endpoint.
- **Search responses:** each item carries `ArtifactRef`s and the indexed fields (snapshot binding, issuer, definitions with parameters, times), never an outcome summary or a verdict.
- **Formats:** times in RFC 3339 UTC; ids and digests exactly in the specification's format.
- **Limits:** sizes and media types are part of the OpenAPI document and answered with `413`, `415` or `422` and a problem code.
- **Access:** all `GET` endpoints are public except `GET /v1/publisher`, which needs the gateway JWT (PROJ-5); `POST /v1/reports/search` is a public read and needs no token (PROJ-8); writes need the gateway JWT; `/health` needs the health token; `/metrics` is on the management port only.

## Logs

- JSON lines on stdout: `ts` (UTC, RFC 3339), `level`, `event` (a stable dotted name such as `artifact.stored`, `report.ingested`, `report.rejected`, `jwks.fetch_failed`, `artifact.deleted`), `requestId`, `publisher` (the gateway `sub`, on writes only), plus event fields such as the digest and the problem code.
- Since PROJ-13: one JSON object per line (stdout for `ofc serve`, stderr for the other commands), event fields as top-level members with their JSON types, never text inside a message; every new event is added to the event catalogue in `docs/operations.md` (a test fails otherwise). Log with SLF4J's fluent API: `LOG.atInfo().setMessage("<event>").addKeyValue("<field>", value).log()`; the event name is a string literal. `error` carries an exception class; only `request.failed` (a `500`) has `stackTrace`.
- Never tokens, request bodies, key material, URL query strings or credentials. URLs are logged as scheme, host and path.

## Commands (`ofc`)

- `serve`, `migrate`, the operator commands (`ownership reassign` and `publisher pseudonymise` from PROJ-5, legal deletion from PROJ-12) and `version`.
- No interactive prompts. Results to stdout, diagnostics to stderr.
- Exit codes: `0` success, `2` usage error or invalid input, `3` internal error.
- Every option also has a configuration-file and an environment-variable form (`OFC_…`) for container use.

## Pages

### URLs (PROJ-15)

| URL | Page |
|---|---|
| `/` | what the OFC is, a report search by snapshot, links to the four lists |
| `/profiles`, `/profiles/<hex>` | profiles (filters `purpose`, `definition`), a profile with its requirements, versions and a "Reports for a snapshot" form |
| `/definitions`, `/definitions/<hex>` | assertion definitions (filters `kind`, `prefix`), a definition with its parameter schema, versions and the profiles that pin it |
| `/issuers`, `/issuers/entry?issuer=<uri>` | the issuer directory (filter `prefix`), an issuer with its keys |
| `/reports`, `/reports/<hex>` | report search (the filters of `GET /v1/reports`), a report with its binding, statements (with what each found, as plain text), refs and readable payload |
| `/digests/<hex>` | any other held artifact (method, schema, schema bundle, codelist, configuration, evidence) |
| `/static/…` | CSS, fonts with their licences, logo mark |
| `/dcat` | the DCAT 3 description of the catalogue and its API (JSON-LD, or Turtle when `Accept` prefers `text/turtle`) |

Lists show the API's items in the API's order (default 100 per page) with a "Next page" link; filters, statuses and problem codes are those of the API endpoint the list shows. A typed detail page given the digest of another type answers `303` to that type's page.

### Colors

The tokens of open-fitness-framework.org, with the same names. Dark mode follows `prefers-color-scheme`.

| Token | Light | Dark | Use |
|---|---|---|---|
| `--ground` | `#f2f5f4` | `#0f1e26` | page background |
| `--surface` | `#ffffff` | `#172a33` | panels, tables |
| `--surface-sunken` | `#e6eeea` | `#1c3440` | chips, footer |
| `--ink` | `#13303f` | `#e8efec` | text |
| `--ink-muted` | `#4a6169` | `#a9bcc0` | secondary text |
| `--line` | `#c5d3ce` | `#2e4652` | borders, table rules |
| `--brand` | `#1d5f94` | `#6fa8d6` | links, primary buttons (text `--on-fill`), focus ring |
| `--brand-strong` | `#164b76` | `#8fbde2` | hover |
| `--brand-tint` | `#dce8f2` | `#1e3a52` | highlighted chips and rows |
| `--on-fill` | `#ffffff` | `#0f1e26` | text on `--brand` |
| `--signal` / `--signal-tint` | `#b14e1c` / `#f6e3d8` | `#e08a5a` / `#3f2a20` | request errors only: `--ink` text on `--signal-tint` with a 4 px `--signal` left border |

- **Not used:** the site's decision and outcome colours (`--signal` for "not fit" and failed tests, `--unknown`), the "signed" marker (`--tag`) and the decorative `--contour`. Outcomes and values are plain text.
- **Contrast:** checked for every text and background pair in both modes; all reach at least 4.5:1. `--signal` text on `--signal-tint` (4.25:1) is not used.

### Typography

- **Display:** Bricolage Grotesque 700 for `h1`–`h3`.
- **Text:** Schibsted Grotesk 400–600, body 16/26 px.
- **Monospace:** `ui-monospace, "SF Mono", Menlo, Consolas, monospace` for ids, digests, parameters and JSON, with `overflow-wrap: anywhere`.
- **Scale (from the site):**
  - `h1` 40/44 px (32/36 on small screens), letter-spacing −0.015em;
  - `h2` 26/30 px, −0.01em;
  - `h3` 20/26 px;
  - lead 19/30 px;
  - navigation 15/20 px, weight 500;
  - small and chips 13/19 px.
- **Font files:** self-hosted WOFF2 files under `/static/fonts/`, with `OFL.txt`; `font-display: swap`.

### Components

- **Layout:** content width 1200 px, reading width 640 px. The site's spacing scale (`--space-1` … `--space-24`, 4–96 px) and radii (`--radius-s` 4, `--radius-m` 12, `--radius-l` 20 px, `--radius-pill`). One column below 720 px.
- **Header:** the OFF logo mark (the site's favicon) with "OFF Catalogue", and navigation: Profiles · Definitions · Issuers · Reports. The current page is marked with `aria-current`.
- **Lists:** tables with `--line` rules and keyset "Next page" links.
- **Detail pages:** metadata as `<dl>`, versions as a table, download links to the exact bytes. A report page shows the decoded payload as escaped, indented JSON, labelled "readable view, the artifact is the stored bytes".
- **Chips:** 13 px, pill-shaped, on `--surface-sunken`, for artifact type, version and "withdrawn". `--brand-tint` chips only for the current filter.
- **Search:** `GET` forms with visible labels and bookmarkable URLs, for example the reports for a snapshot id or digest.
- **Buttons:** as on the site: minimum height 48 px, `--radius-m`, primary on `--brand`, secondary with an `--ink-muted` border.
- **Focus:** `:focus-visible` with a 2 px `--brand` outline and a 3 px offset.
- **Footer:** on `--surface-sunken`, with links to the OpenAPI document, the DCAT view and the specification, and the fixed note: "This catalogue makes no claims about validity, trust or fitness."
- **Error pages** (`404`, `410`, request errors): the error style above, with the problem code shown.
- **Empty results:** one plain sentence, never an empty table.

### Rules

- WCAG 2.2 AA; semantic HTML; every page works without JavaScript (none is shipped).
- No cookies, so no consent banner. No external resources: `Content-Security-Policy: default-src 'self'`.
- English only.
- **Not taken from the site:** tilted tags and stamps, contour and network illustrations, decision and outcome marks.
