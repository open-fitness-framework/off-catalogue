# Design: PROJ-15 Read-Only Pages and DCAT View

**Spec:** [spec.md](spec.md)

## A) Components

```
off-catalogue-core (no HTTP)
+-- search/DefinitionSearch          the definitions list: id order (byte order), then storage time
|                                    and digest; filters kind and id prefix; withdrawn ones left out
|                                    unless included; keyset pages with an opaque cursor
+-- search/DefinitionFilter, DefinitionItem, DefinitionPage, DefinitionCursor
+-- db/migration/V9                  two partial indexes on the published versions of definitions
                                     (by id, and by kind then id)

off-catalogue-server
+-- DefinitionRoutes                 GET /v1/definitions (public, JSON like the other lists)
+-- SearchRoutes / IssuerRoutes      the parsing of their query parameters is opened up, so that the
|                                    pages check filters exactly as the API does
+-- pages/                           the read-only pages (jte templates, precompiled at build time)
|   +-- PageRoutes                   one handler per page; calls the same core queries as the API
|   +-- PageSettings                 operator details (OFC_OPERATOR_NAME, OFC_OPERATOR_URL,
|   |                                OFC_CONTACT_EMAIL, OFC_LEGAL_NOTICE_URL, OFC_PRIVACY_URL)
|   +-- PageErrors                   400 / 404 / 410 as HTML error pages on page routes
|   +-- views (records)              what each template shows, already formatted
|   +-- /static/                     CSS, the two web fonts with their OFL texts, the OFF logo mark
|                                    with its licence notice
+-- dcat/DcatView                    GET /dcat: one list of triples, written as JSON-LD or Turtle
+-- cli/ServeCommand                 reads the operator settings (exit code 2 on an invalid one),
                                     registers pages, /dcat and /v1/definitions

src/main/jte (templates)
+-- layout                           header (logo mark, "OFF Catalogue", navigation with
|                                    aria-current), main, footer (OpenAPI, DCAT, specification, the
|                                    no-claims note, operator details)
+-- home                             one paragraph on the OFC, report search form, links to lists
+-- profiles, profile                list (filters purpose, definition) and detail page
+-- definitions, definition          list (filters kind, prefix) and detail page
+-- issuers, issuer                  list (filter prefix) and detail page
+-- reports, report                  search (all filters of GET /v1/reports) and detail page
+-- digest                           generic page for the other artifact types
+-- error                            400 / 404 / 410 with the problem code

off-catalogue-preview (new module, never in the image)
+-- Preview                          embedded PostgreSQL + filesystem blob store, migrates, stores the
                                     PROJ-11 core examples directly, then runs `ofc serve` on $PORT

off-catalogue-e2e
+-- PagesE2EIT                       every page type against the test environment, writes the list
|                                    of page URLs for the browser check
scripts/pages/                       browser check: axe-core (WCAG 2.2 A/AA) in light and dark mode,
                                     W3C HTML checker (vnu), on every listed URL
```

### Page URLs

| URL | Shows | Core query (same as the API endpoint) |
|---|---|---|
| `/` | what the OFC is, report search, links | none |
| `/profiles` | profile list | `GET /v1/profiles` |
| `/profiles/<hex>` | one profile | metadata, bytes, versions list of the id |
| `/definitions` | definition list | `GET /v1/definitions` |
| `/definitions/<hex>` | one definition | metadata, bytes, versions list, `GET /v1/profiles?definition=` |
| `/issuers` | issuer list | `GET /v1/issuers` |
| `/issuers/entry?issuer=<uri>` | one issuer | `GET /v1/issuers?issuer=` |
| `/reports` | report search | `GET /v1/reports` |
| `/reports/<hex>` | one report | metadata, bytes, versions list of the report id (variants) and the metadata of each variant |
| `/digests/<hex>` | any other artifact type | metadata; `303` to the typed page for report, profile, definition |
| `/dcat` | DCAT catalog | none |
| `/static/…` | CSS, fonts, logo | none |

A typed page asked for a digest of another type (e.g. `/profiles/<hex>` with a definition) answers `303` to that type's page (EC-10); for the six other types it goes to `/digests/<hex>`.

## B) Data Model

Nothing new is stored. One migration adds two indexes:
- the published versions of definitions sorted by id (and digest), and
- the same sorted by kind, then id,

both limited to definitions (partial indexes), so that `GET /v1/definitions` reads definitions in id order without touching profiles or reports. Storage time comes from the existing id table (its primary key), the withdrawal time from the withdrawal table (its primary key).

A definitions page item: `id`, `digest`, `href`, `version`, `name`, `kind`, and `withdrawnAt` when withdrawn.

The DCAT view and the pages hold no state. The operator details are five optional settings, read once at start.

## C) Technical Decisions

- **The pages are a second adapter next to the API:** each page handler calls the same core service the API endpoint calls (profile search, report search, issuer directory, definitions list, artifact metadata, versions list, bytes). Filters are parsed by the API's own parsing code, so a value the API refuses is refused by the page with the same status and problem code. Empty form fields are dropped before parsing, so an empty form is "no filter".
- **Page size:** lists show 50 items per page by default (`limit` is accepted like in the API); one page is held in memory at most. Detail pages list at most 100 other versions and 100 profiles that pin a definition, each with a "more" link to the full list when there are more.
- **Equivocation:** the report page reads the versions list of the report `id` and the metadata of each listed digest; variants are the other digests with the same issuer. The page says neutrally that the issuer stored another report with the same `id` and different content.
- **Matched requirement ids** on `/reports` with a profile come from the API's answer (`matches`).
- **Readable payload:** the JWS payload is decoded (base64url) and shown pretty-printed as escaped text; the stored bytes stay the artifact (download link).
- **Templates:** jte, precompiled at build time by the jte Maven plugin, HTML content type with automatic escaping, so stored text is always shown as text. The pages use jte directly (no Javalin rendering plugin is needed).
- **Security headers on every page and on `/dcat`:** `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, no cookies. No `<script>`, no inline event handlers, no inline styles (they would need `'unsafe-inline'`).
- **Dark mode** follows `prefers-color-scheme` with the token values of `docs/design-system.md`.
- **Error pages:** a request error on a page route (400, 404, 410) is answered as an HTML page in the error style with the problem code, never as JSON. An unexpected error stays a `500`.
- **DCAT:** the description is built once as a list of triples and written either as JSON-LD (default, also for `text/html` and `*/*`) or as Turtle (when `Accept` prefers `text/turtle`), so both carry the same triples. The catalog has a title, a description, `foaf:homepage` (the pages), `dct:conformsTo` (OFF 0.3), the publisher and contact point when set, and one `dcat:service`: a `dcat:DataService` with `dcat:endpointURL` (the root of the API, the server of the OpenAPI document) and `dcat:endpointDescription` (`/openapi.json`). Without `OFC_PUBLIC_BASE_URL` the URLs are relative references, resolved against the URL of `/dcat`.
- **Operator settings:** name (1–200 characters, no control characters), operator URL, legal notice URL and privacy URL (absolute `http(s)` URLs), contact e-mail (a plain address). An invalid value stops `ofc serve` with exit code 2 naming the setting; unset or empty values show nothing.
- **Preview:** a separate module, so that its code and embedded PostgreSQL never reach the image. It starts embedded PostgreSQL and a filesystem blob store in a temporary folder, runs the migrations, publishes the PROJ-11 definitions and profiles through the core publication, ingests the reports signed at load time (as PROJ-11 does) with an issuer-key lookup that answers from the examples' public keys (the preview has no issuer key hosts), and then runs `ofc serve` on all interfaces at `$PORT`. To give the generic digest page content it also stores each example's trust policy as a `configuration` artifact under its id from `artifacts.json`.
- **Browser checks (AC-6):** a Node script with Playwright, `@axe-core/playwright` (WCAG 2.2 A and AA rules) and the W3C HTML checker (`vnu-jar`) opens every page URL in light and dark mode. The E2E test writes the URLs it visited; the `e2e` command then runs the script against the same test environment. The same script is run against the preview in the factory.

## D) Dependencies

- `gg.jte:jte` (runtime) and `gg.jte:jte-maven-plugin` (build): the templates, as planned in `docs/stack.md`.
- `io.zonky.test:embedded-postgres` at compile scope in the new preview module only (already a test dependency elsewhere).
- Test scope: an RDF parser (Eclipse RDF4J Rio for Turtle and JSON-LD) to check that both DCAT formats parse and hold the same triples.
- Browser check (outside Maven, `scripts/pages/`): `playwright`, `@axe-core/playwright`, `vnu-jar`, pinned in a lock file.
- Fonts (OFL 1.1) and the logo mark (W3C Document License) are copied from `off-website`.

## E) Backend Needed?

Yes: one new read endpoint (`GET /v1/definitions`) with its query and indexes, server-rendered pages and the DCAT view. All reads, no writes.

## F) Operations

- **New dependencies → health check:** none.
- **New state → `state`:** none (two indexes in the existing database).
- **New secrets (names only):** none. Five new optional settings (`OFC_OPERATOR_NAME`, `OFC_OPERATOR_URL`, `OFC_CONTACT_EMAIL`, `OFC_LEGAL_NOTICE_URL`, `OFC_PRIVACY_URL`), documented in `docs/operations.md`; none is secret.
- **Feature flag:** none. The pages are read-only views of public API data.
- **Preview:** `.factory/setup.json` → `preview` starts the preview module.
- **E2E:** the `e2e` command also runs the browser check of the pages.

## Decision Log

- **Decision:** definitions list from the published versions with two partial indexes | **Alternative:** a new search table for definitions filled at publication and withdrawal | **Trade-off:** no new write path and no backfill; the storage time comes from a primary-key lookup per row (2026-12-07)
- **Decision:** pages reuse the API's parsing of filters | **Alternative:** separate form parsing | **Trade-off:** a few parsing methods become public; in return pages and API can never disagree on a refused value (2026-12-07)
- **Decision:** equivocation variants from the versions list of the report id plus the metadata of each digest | **Alternative:** a new query on the report table | **Trade-off:** one metadata lookup per version (at most 100), but no query without an `EXPLAIN` test (2026-12-07)
- **Decision:** JSON-LD and Turtle written from one list of triples | **Alternative:** an RDF library at runtime | **Trade-off:** a small writer of our own; the test parses both with RDF4J (2026-12-07)
- **Decision:** browser checks with Playwright + axe-core + vnu as a Node script | **Alternative:** a Java browser driver | **Trade-off:** a second tool chain in the E2E step, but the reference implementations of both checks (2026-12-07)
- **Decision:** the preview also stores each example's trust policy as a `configuration` artifact | **Alternative:** a made-up evidence file | **Trade-off:** keeps to the vendored examples while giving the generic digest page content (2026-12-07)

## Implementation (deviations from the plan above)

- **Withdrawal time of a definition:** reading it from the withdrawal table per row made PostgreSQL scan that table (hash anti join) once definitions were filtered by withdrawal. Migration V9 therefore adds `withdrawn_at` to `published_version`, filled from the withdrawal table and written in the same transaction as every withdrawal and reinstatement of a definition, like the search rows of PROJ-12 (V8). The `EXPLAIN` tests cover every shape of `GET /v1/definitions` on 100,000 artifacts and the new update statement. During a rollout, a definition withdrawn or reinstated by the previous image keeps its old mark until it is withdrawn or reinstated again (expand-only migration).
- **Page size:** lists use the API's default of 100 items (not 50), so that a page and its API call always agree; `limit` is accepted as in the API.
- **New problem code:** `ISSUER_NOT_FOUND` (404) for `/issuers/entry?issuer=…` with an issuer the directory does not list; it is also in the `Problem` code list of `openapi.yaml`, although no API endpoint answers it yet.
- **Error pages:** routes mark themselves as pages with a request attribute; the server's exception handlers then answer HTML through the page renderer instead of problem JSON. `/dcat` and the API keep problem JSON.
- **Preview start:** `scripts/preview.sh` runs the preview JAR; as root it switches to the user `nobody`, because PostgreSQL refuses to run as root. The JAR leaves out the PostgreSQL binaries for Windows and macOS (60 MB instead of 160 MB).
- **Browser:** the check script uses `playwright-core` with the installed Chromium of the factory, or the Google Chrome of the CI runner, so that no browser is downloaded.
- **Test environment:** `deploy/compose.test.yml` sets test values for the five operator settings, so that the E2E tests see the footer and the DCAT publisher.
