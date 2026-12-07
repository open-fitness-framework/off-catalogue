# PROJ-15: Read-Only Pages and DCAT View

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-4 (byte URLs, metadata, versions list, resolution)
- PROJ-5 (publisher label in the metadata)
- PROJ-6 (profiles and definitions with `version`, `name`, `purpose`, `kind`)
- PROJ-7 (reports, equivocation)
- PROJ-8 (report and profile search)
- PROJ-9 (issuer directory)
- PROJ-11 (the vendored core examples, used as preview data)
- PROJ-12 (withdrawal and `withdrawn=include`, `410` of deleted digests)
- PROJ-16 (other artifact types, shown on the generic digest page)

## User Stories
- As a person exploring the catalogue I want to browse profiles, definitions, issuers and the reports for a snapshot in my browser so that I can see what exists without using the API.
- As a profile author I want to see a definition's parameter schema, its versions and the profiles and reports that use it so that I can decide whether to reuse it.
- As an evaluator I want to open a report and read its binding, statements and payload, and download its exact bytes, so that I can check what I am about to pin.
- As someone checking an issuer I want to see its JWKS link, the keys its reports were signed with and its reports so that I can confirm the keys out of band.
- As a data portal I want a DCAT description of the catalogue and its API so that I can list the OFC as a data service.
- As an agent I want to list definitions through the API, as the Definitions page does, so that I can find definitions before writing requirements.
- As the operator of the combined deployment I want to name myself and link my legal notice and privacy statement so that the public pages meet my obligations.
- As the maintainer I want each pull request's preview to show these pages with the specification's examples so that I can review them before merging.

## Out of Scope
- Writing through the pages (publication, ingest, upload, withdrawal); any login or cookie
- Client-side JavaScript, a theme switch (dark mode follows the browser), languages other than English
- Rendering or embedding stored bytes (images, PDFs, HTML of uploads): pages only link to the byte URLs
- Per-artifact entries in the DCAT view (one `dcat:Dataset` per report, profile or definition); DCAT for data assets
- Full-text search, facets, totals, sorting other than the API's
- Trust policies, decisions or any outcome colouring
- A sitemap, feeds, analytics

## Acceptance Criteria

**Definitions list (API)**
- [ ] AC-1: Given `GET /v1/definitions`, then it answers `200` JSON without a token, with items `id`, `digest`, `href`, `version`, `name` and `kind`, sorted by `id` in byte order, then by `storedAt` and digest; filters `kind` (`test`, `measurement`) and `prefix` (of the `id`) combine with AND; withdrawn definitions are left out unless `withdrawn=include` (PROJ-12); paging, `next`, `Link` and the `400` cases as in PROJ-9 AC-8 and AC-10; an empty result is `200` with an empty list.
- [ ] AC-2: Given `openapi.yaml`, then it describes `GET /v1/definitions` and `GET /dcat`; given at least 100,000 stored artifacts in embedded PostgreSQL, the query plan of every `GET /v1/definitions` shape (each filter, with and without cursor) uses an index and no sequential scan.

**Every page**
- [ ] AC-3: Given any page, then it is HTML rendered on the server with no `<script>` element and no inline event handler; styles, fonts and the logo come only from `/static/`; the response has `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff` and no `Set-Cookie`.
- [ ] AC-4: Given any page, then it has the header (logo mark, "OFF Catalogue", navigation Profiles · Definitions · Issuers · Reports with `aria-current` on the current one) and the footer (links to `/openapi.json`, `/dcat` and the specification, the note "This catalogue makes no claims about validity, trust or fitness.", and the operator details of AC-20 when set), in the colours, type and components of `docs/design-system.md`, light and dark by `prefers-color-scheme`.
- [ ] AC-5: Given text from stored documents or settings (ids, names, descriptions, parameters, payloads, labels, operator details), then it is shown escaped, so that markup in it is displayed as text; ids, digests, parameters and JSON are in the monospace style and wrap instead of overflowing.
- [ ] AC-6: Given any page type, in light and dark mode, then an automated WCAG 2.2 A and AA check (axe-core rules) reports no violation and the HTML passes the W3C HTML checker without errors; every page works with the keyboard alone and shows a visible focus.
- [ ] AC-7: Given a list page, then its filters are a `GET` form with visible labels whose URL can be bookmarked, it shows the API's items in the API's order with a "Next page" link when there are more (no totals), and one plain sentence instead of an empty table when there are none; an "Include withdrawn" checkbox maps to `withdrawn=include`.
- [ ] AC-8: Given a filter value the API refuses, a digest the OFC does not hold, or a deleted digest, then the page answers with the same status (`400`, `404`, `410`) and an error page in the error style showing the problem code; a `410` page shows `deletedAt` and the reason category (PROJ-12).
- [ ] AC-9: Given a detail page of a withdrawn digest, then it is still shown, with a "withdrawn" chip and `withdrawnAt`; list items of withdrawn digests (with "Include withdrawn") carry the same chip.
- [ ] AC-10: Given a detail page of a digest with a publisher label (PROJ-5), then it shows "Published by" with the label; without a label it shows nothing about the publisher; no page shows a `sub`.
- [ ] AC-11: Given any page, then no text says or implies validity, trust or fitness ("verified", "valid", "trusted", "fit"); outcomes and values are plain text without colours; report search results say that they are candidates.

**Pages**
- [ ] AC-12: Given `/`, then it says in one paragraph what the OFC is, has a report search form (`snapshotId`, `assetId`, `digest` with `digestKind`) that leads to `/reports`, and links to the four lists.
- [ ] AC-13: Given `/profiles` (filters `purpose`, `definition`), then each item shows name, `id`, version and purpose and links to `/profiles/<hex>`; that page shows `id`, version, name, purpose, `storedAt`, the requirements (requirement `id`, definition linked to its page, parameters as JSON, the condition as text), the other versions of the `id` from the versions list, a "Reports for a snapshot" form that searches `/reports` with this profile and a `snapshotId`, and a download link to the byte URL.
- [ ] AC-14: Given `/definitions` (filters `kind`, `prefix`, from AC-1), then each item shows name, `id`, version and kind and links to `/definitions/<hex>`; that page shows `id`, version, name, kind, description, value type and unit as the document states them, the parameter schema as JSON, the other versions of the `id`, the profiles that pin it (`GET /v1/profiles?definition=` with its digest), a link to the reports with records for it, and a download link.
- [ ] AC-15: Given `/issuers` (filter `prefix`), then each item shows the issuer URI, `lastReportAt` and `reportCount` and links to `/issuers/entry?issuer=<uri>`; that page shows the issuer URI, the JWKS link as a plain external link, `firstReportAt`, `lastReportAt`, `reportCount`, the `kids` table and a link to its reports, and says that being listed implies no trust.
- [ ] AC-16: Given `/reports` (filters `snapshotId`, `assetId`, `representationId`, `digest` with `digestKind`, `issuer`, `definition` with `definitionDigest` and `parameters`, `profile` with `profileDigest`), then each item shows the snapshot, issuer, `issuedAt`, `validFrom`, `validUntil`, a note when it is an equivocating variant and, with a profile, the matched requirement ids, and links to `/reports/<hex>`.
- [ ] AC-17: Given `/reports/<hex>`, then it shows the report `id`, the issuer (linked to its issuer page), `kid`, the full subject binding, the times, the statements (definitions linked), the evidence and method refs (linked to `/digests/<hex>` when the OFC holds them, otherwise shown as `id` and digest), the decoded payload as escaped, indented JSON labelled "readable view, the artifact is the stored bytes", and a download link to the JWS; for an equivocating variant it says, without judging, that the issuer has stored another report with the same `id` and different content, and links to the other variants.
- [ ] AC-18: Given `/digests/<hex>` for a held digest of another type (method, schema, schema bundle, codelist, configuration, evidence), then it shows artifact type, media type, size, `storedAt`, the ids, the publisher label and the withdrawal state, and a download link; for a report, profile or definition digest it redirects with `303` to that type's page.

**DCAT view**
- [ ] AC-19: Given `GET /dcat`, then it answers a DCAT 3 description: the OFC as `dcat:Catalog` (title, description, `foaf:homepage` the pages, `dct:conformsTo` the OFF 0.3 specification) with one `dcat:service`, a `dcat:DataService` whose `dcat:endpointURL` is the API and whose `dcat:endpointDescription` is `/openapi.json`; no `dcat:dataset`. It is JSON-LD (`application/ld+json`) unless the `Accept` header prefers `text/turtle`; both parse as RDF and contain the same triples. URLs are absolute when `OFC_PUBLIC_BASE_URL` is set, otherwise relative to the document.

**Operator details**
- [ ] AC-20: Given the optional settings `OFC_OPERATOR_NAME` (at most 200 characters), `OFC_OPERATOR_URL`, `OFC_CONTACT_EMAIL`, `OFC_LEGAL_NOTICE_URL` and `OFC_PRIVACY_URL` (absolute `http(s)` URLs, an e-mail address), then each set value appears in the page footer and, for name, URL and e-mail, as the catalog's `dct:publisher` and `dcat:contactPoint` in the DCAT view; an unset value shows nothing; an invalid value makes `ofc serve` exit with code `2` naming the setting.

**Preview, tests and documentation**
- [ ] AC-21: Given `.factory/setup.json`, then `preview` starts the OFC on `$PORT` on all interfaces with embedded PostgreSQL and the filesystem store, holding the core examples vendored by PROJ-11 (their reports signed as there and stored directly, because the preview has no issuer key hosts), so that every page type shows content; this preview code is not part of the image.
- [ ] AC-22: Given the E2E tests in the test environment, then they open every page type with stored profiles, definitions, reports, an issuer and an evidence object, a withdrawn and a deleted digest, an empty list, a second page with a small limit, a refused filter and an unknown digest, and check AC-3 to AC-11 on them; and they read `/dcat` in both formats.
- [ ] AC-23: Given the pages, then they use only the queries of the API endpoints they show (and of AC-1), so that the `EXPLAIN` tests of those endpoints cover them; a page holds at most one page of items in memory.
- [ ] AC-24: Given `docs/operations.md` and `README.md`, then they list the operator settings, the page URLs and `/dcat`; `docs/design-system.md` names the page URLs, and `docs/stack.md` describes the preview instead of saying that it is off.

## Edge Cases
- EC-1: A stored name or description containing `<script>` or `<img onerror=…>` → shown as text (AC-5).
- EC-2: A 2,048-character id or a long digest → wraps inside its cell; the layout keeps one column below 720 px.
- EC-3: An issuer URI with `&`, `#` or non-ASCII characters → percent-encoded in links and the `issuer` parameter, compared exactly.
- EC-4: A report whose payload is close to 1 MiB → the readable view shows all of it; the page stays within memory limits.
- EC-5: A profile pinning a definition that was legally deleted → the requirement still shows the pin; its link leads to the `410` page.
- EC-6: Equivocating variants → each variant's page links to the others.
- EC-7: An evidence ref in a report whose digest the OFC does not hold → shown as `id` and digest, without a link.
- EC-8: `GET /dcat` with `Accept: text/html` or `*/*` → JSON-LD.
- EC-9: No operator settings → footer without operator details; DCAT catalog without publisher and contact point.
- EC-10: A request for `/profiles/<hex>` with the digest of a definition → `303` to `/definitions/<hex>` (likewise for every typed page and type).

## Technical Requirements (optional)
- jte templates precompiled at build time, as in `docs/stack.md`; the pages are an adapter in `off-catalogue-server` (`pages`, `dcat`) that calls the same core queries as the API.
- The fonts with `OFL.txt`, and the OFF logo mark from `off-website` (`public/favicon.svg`, W3C Document License with its copyright notice), are shipped under `/static/`.
- PROJ-13 (observability): whichever is merged second gives the page and `/dcat` routes their route templates in `http.request` and the metrics.

## Open Questions
- [ ] _none_

## Product Decisions
- The Definitions page needs a list, so the API gets `GET /v1/definitions` (filters `kind` and `prefix`); pages never show more than the API offers, and agents can find definitions too (2026-12-07).
- Pages: home with a snapshot search; profiles, definitions, issuers and reports, each as a list and a detail page; a generic page for other digests. Detail pages show the publisher label, never the `sub`; withdrawn digests stay reachable with a chip (2026-12-07).
- The DCAT view describes only the catalog and its API as a data service, not each artifact, so harvesters list the OFC and follow the API (2026-12-07).
- The preview of each pull request holds the specification's core examples from PROJ-11, stored directly, so that every page shows realistic content; PROJ-15 is built after PROJ-11 (2026-12-07).
- The operator can name themselves and link a legal notice and privacy statement through optional settings, shown in the footer and in the DCAT catalog; nothing is shown when unset (2026-12-07).
