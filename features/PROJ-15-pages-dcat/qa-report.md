# QA Report: PROJ-15 Read-Only Pages and DCAT View (#55)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** `2773814` (tests and code; this report is added after it)

## Result
**Production-ready:** Yes
- Acceptance criteria: 24 of 24 passed locally or in automated tests; for AC-22 the E2E test was written and compiled here, and it runs in the CI test environment of the pull request (the factory container has no Docker)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (two found and fixed during QA, see below)

## Acceptance Criteria
- ✅ AC-1: `GET /v1/definitions` without a token: items, byte order of `id`, then `storedAt` and digest; `kind` and `prefix` combine; withdrawn ones only with `withdrawn=include`; `next` and `Link`; every 400 code; empty result `200` (`DefinitionsApiTest`, `DefinitionSearchTest`, every answer checked against `openapi.yaml`).
- ✅ AC-2: `openapi.yaml` describes `/v1/definitions` and `/dcat` (`OpenApiDocumentTest`); `DefinitionQueriesExplainTest` checks every shape (each filter, with and without cursor, withdrawn included or not) on 100,000 artifacts: an index on `published_version`, no sequential scan; `ArtifactQueriesExplainTest` covers the new withdrawal update.
- ✅ AC-3: no `<script>`, no inline handlers, styles, fonts and logo only from `/static/`, CSP, `nosniff`, no `Set-Cookie`, on all page types and error pages (`PagesTest.everyPageIsPlainHtmlWithTheSecurityHeadersAndTheLayout`).
- ✅ AC-4: header with logo, title and navigation with `aria-current` on the current section only; footer with `/openapi.json`, `/dcat`, the specification and the note; operator details when set (`PagesTest`, `LayoutFooterTest`); light and dark checked by eye and by axe.
- ✅ AC-5: markup in names, interpretations, parameters and operator details is shown as text (`PagesTest.storedMarkupIsShownAsText`, `LayoutFooterTest`); ids, digests and JSON in monospace with `overflow-wrap: anywhere`.
- ✅ AC-6: `scripts/pages/check.mjs` against the preview: 21 pages (every page type, error pages, an empty list, a second page), light and dark: no axe-core WCAG 2.2 A/AA violation, no Nu HTML checker error, a visible outline on each of the first six Tab stops. One finding fixed during QA (B-1).
- ✅ AC-7: `GET` forms with visible labels, bookmarkable URLs, the API order, "Next page" with the filters kept, no totals, one sentence instead of an empty table, "Include withdrawn" → `withdrawn=include` (`PagesTest.listsAreBookmarkableGetFormsWithPagingAndAnEmptySentence`).
- ✅ AC-8: `400` (refused filter, bad digest, missing issuer), `404` (unknown digest, unknown issuer), `410` with `deletedAt` and the reason category, each as an HTML error page with the problem code; the API still answers problem JSON (`PagesTest`). One wording fix during QA (B-2).
- ✅ AC-9: a withdrawn digest's page shows the "withdrawn" chip and `withdrawnAt`; list items with "Include withdrawn" and the versions table carry the chip.
- ✅ AC-10: "Published by" with the label; nothing without a label; no `sub` on any page (`PagesTest`).
- ✅ AC-11: no "verified", "valid", "trusted" or "fit" in the visible text of any page; outcomes and values are plain text without colours (the report page's Result column); the report list says that results are candidates.
- ✅ AC-12: home page paragraph, report search (`snapshotId`, `assetId`, `digest`, `digestKind`) to `/reports`, links to the four lists.
- ✅ AC-13: profile list and page: id, version, name, purpose, `storedAt`, requirements with linked definition, parameters as JSON, condition as text, other versions, "Reports for a snapshot" form with the profile and its digest, download link.
- ✅ AC-14: definition list and page: id, version, name, kind, texts, value type and unit, parameter schema as JSON, versions, the profiles that pin it, a link to its reports, download link.
- ✅ AC-15: issuer list and page: URI, `lastReportAt`, `reportCount`, JWKS link, first and last report, kids table, link to its reports, "implies no trust".
- ✅ AC-16: report list with snapshot, issuer, times, the equivocation note and, with a profile, the matched requirement ids.
- ✅ AC-17: report page: id, linked issuer, kid, binding, times, statements with linked definitions and what each found (value with type and unit, the outcome of a test, the execution status, the details; rework after acceptance round 1, finding F-1), method and evidence refs (linked when held), the escaped indented payload with its label, download link; equivocating variants link each other.
- ✅ AC-18: `/digests/<hex>` for other types shows type, media type, size, `storedAt`, ids, label, withdrawal state and download; report, profile and definition digests answer `303`.
- ✅ AC-19: `/dcat`: `dcat:Catalog` with title, description, homepage, `dct:conformsTo` OFF 0.3 and one `dcat:service`; the `dcat:DataService` with `endpointURL` and `endpointDescription`; no dataset; JSON-LD and Turtle parse with RDF4J and are isomorphic; absolute URLs with a base URL, relative without (`DcatViewTest`).
- ✅ AC-20: the five settings in the footer; name, URL and e-mail as `dct:publisher` and `dcat:contactPoint`; unset shows nothing; an invalid value makes `ofc serve` exit `2` naming the setting (`OperatorSettingsTest`, `OfcTest`, `DcatViewTest`).
- ✅ AC-21: `preview` runs `scripts/preview.sh`: embedded PostgreSQL, the filesystem store, the 12 definitions, 3 profiles and 7 reports of PROJ-11 plus 3 configurations, `ofc serve` on `$PORT` on all interfaces (`PreviewDataTest`, and run locally); the preview module is not in the image (`Dockerfile` builds only the server).
- ✅ AC-22: `PagesE2EIT` covers every page type with stored data, a withdrawn and a deleted digest, an empty list, a second page with `limit=1`, a refused filter, an unknown digest and `/dcat` in both formats; `scripts/pages/check.sh` then checks AC-6 on its URLs. Compiled here; it runs in the CI test environment of the pull request.
- ✅ AC-23: the pages call the parsing and queries of the API endpoints they show (`SearchRoutes`, `IssuerRoutes`, `DefinitionRoutes`, the artifact store), one page of items at a time; detail lists are capped at 100.
- ✅ AC-24: `docs/operations.md` and `README.md` list the settings, page URLs and `/dcat`; `docs/design-system.md` has the URL table; `docs/stack.md` describes the preview.

## Edge Cases
- ✅ EC-1: `<script>` and `<img onerror>` in a stored definition are shown as text.
- ✅ EC-2: ids and digests wrap (`overflow-wrap: anywhere`); one column below 720 px (screenshot at 375 px).
- ✅ EC-3: an issuer URI with `?` and `&` and percent-encoded non-ASCII characters is percent-encoded in links and found exactly. The OFC refuses issuers with raw non-ASCII characters at ingest, so such an issuer cannot appear.
- ✅ EC-4: `PagesTest.aReportCloseToOneMebibyteIsShownInFull` ingests a report whose JWS is close to 1 MiB (above 1,000,000 bytes, the limit is 1,048,576) and checks that its page answers 200 and shows the payload up to its last member; reports are decoded one at a time.
- ✅ EC-5: a profile pinning a deleted definition keeps the pin; its link answers `410`.
- ✅ EC-6: equivocating variants link each other.
- ✅ EC-7: a method ref whose digest is not held is shown as id and digest without a link.
- ✅ EC-8: `Accept: text/html` and `*/*` get JSON-LD.
- ✅ EC-9: no settings: no operator part in the footer, no publisher or contact point in DCAT.
- ✅ EC-10: every typed page and `/digests` redirects with `303` to the page of the digest's type.

## Bugs (found and fixed during QA)
- **B-1 (Low, fixed):** the Nu HTML checker refused `aria-labelledby` on the payload `<pre>`. The label is now on a region around it.
- **B-2 (Low, fixed):** the `410` page said "Deleted at" instead of `deletedAt`. Now uses the field name, like the other metadata labels.
- Also fixed: two existing migration tests copied all columns of the current schema into an older one; they now copy only the columns the older schema has and count V9.

## Security
- XSS: every stored text goes through jte's HTML escaping; operator URLs must be absolute `http(s)` (no `javascript:`); the CSP forbids scripts and inline styles anyway.
- No cookies, no sessions, no write routes on pages; `/static/` serves a fixed whitelist only (`/static/../pom.xml` answers `404`).
- `303` targets are built from the stored type and digest only, so there is no open redirect.
- No `sub` on any page or in DCAT; the publisher label is already public (PROJ-5).
- No keys in the repository: report keys are generated at test time; the preview signs the vendored public `TEST-ONLY` examples at start, as PROJ-11 does.

## Automated Tests
- Unit and integration (`./mvnw -B install`, all modules, coverage gates met): core `DefinitionSearchTest`, `DefinitionQueriesExplainTest`, `DefinitionMigrationTest`; server `PagesTest` (18), `DefinitionsApiTest`, `DcatViewTest`, `OperatorSettingsTest`, `LayoutFooterTest`, `JsonTextTest`, `OfcTest`; preview `PreviewDataTest`.
- Browser: `scripts/pages/check.mjs` (axe-core, Nu HTML checker, keyboard focus), 21 pages, light and dark: no findings.
- E2E: `PagesE2EIT` (CI test environment).

## Screenshots
![Home: what the OFC is, snapshot search, the four lists](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657609-home.png?raw=true)
![Reports list: GET form, candidates note](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657612-reports-list.png?raw=true)
![Report page: metadata, issuer link, kid, times](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657616-report-detail.png?raw=true)
![Profile page with the Reports for a snapshot form](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657619-profile-detail.png?raw=true)
![Definitions list](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657624-definitions-dark.png?raw=true)
![Generic digest page (configuration)](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657627-digest-page.png?raw=true)
![Error page with the problem code](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657630-error-400.png?raw=true)
![Report page at 375 px](https://github.com/open-fitness-framework/off-catalogue/blob/factory-assets/screenshots/issue-55/1796657634-report-375.png?raw=true)
