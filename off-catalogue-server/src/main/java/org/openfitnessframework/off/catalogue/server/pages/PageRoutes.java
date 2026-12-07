package org.openfitnessframework.off.catalogue.server.pages;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.ingest.ReportInfo;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.issuer.IssuerEntry;
import org.openfitnessframework.off.catalogue.issuer.IssuerFilter;
import org.openfitnessframework.off.catalogue.issuer.IssuerPage;
import org.openfitnessframework.off.catalogue.issuer.KidUse;
import org.openfitnessframework.off.catalogue.search.DefinitionItem;
import org.openfitnessframework.off.catalogue.search.DefinitionPage;
import org.openfitnessframework.off.catalogue.search.ProfileFilter;
import org.openfitnessframework.off.catalogue.search.ProfileItem;
import org.openfitnessframework.off.catalogue.search.ProfilePage;
import org.openfitnessframework.off.catalogue.search.ReportItem;
import org.openfitnessframework.off.catalogue.search.ReportPage;
import org.openfitnessframework.off.catalogue.server.ArtifactRoutes;
import org.openfitnessframework.off.catalogue.server.DefinitionRoutes;
import org.openfitnessframework.off.catalogue.server.ErrorPage;
import org.openfitnessframework.off.catalogue.server.IssuerRoutes;
import org.openfitnessframework.off.catalogue.server.ProblemCode;
import org.openfitnessframework.off.catalogue.server.ProblemException;
import org.openfitnessframework.off.catalogue.server.Problems;
import org.openfitnessframework.off.catalogue.server.PublicUrls;
import org.openfitnessframework.off.catalogue.server.QueryParameters;
import org.openfitnessframework.off.catalogue.server.SearchRoutes;
import org.openfitnessframework.off.catalogue.store.Artifact;
import org.openfitnessframework.off.catalogue.store.ArtifactRef;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.BlobNotFoundException;
import org.openfitnessframework.off.catalogue.store.DocumentSummary;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Tombstone;
import org.openfitnessframework.off.catalogue.store.VersionsPage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The read-only pages (PROJ-15): server-rendered HTML without JavaScript or cookies. Each page
 * calls the same core queries as the API endpoint whose data it shows, and checks its filters with
 * the API's own parsing, so a value the API refuses is refused here with the same status and code.
 */
public final class PageRoutes {

  /** The Content-Security-Policy of every page (AC-3). */
  public static final String CSP = "default-src 'self'; frame-ancestors 'none'";

  /** Most versions, pinning profiles and variants a detail page lists. */
  static final int DETAIL_LIMIT = 100;

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
          .build();

  private final ArtifactStore store;
  private final ReportRecords records;
  private final SearchRoutes search;
  private final DefinitionRoutes definitions;
  private final IssuerRoutes issuers;
  private final PublicUrls urls;
  private final OperatorSettings operator;
  private final PageRenderer renderer = new PageRenderer();
  private final ErrorPage errorPage = this::writeError;

  /**
   * Creates the pages.
   *
   * @param store the artifact store (metadata, bytes, versions)
   * @param records the report rows
   * @param search the report and profile search of the API
   * @param definitions the definitions list of the API
   * @param issuers the issuer directory of the API
   * @param urls builder of the URLs
   * @param operator the operator details of the footer
   */
  public PageRoutes(
      ArtifactStore store,
      ReportRecords records,
      SearchRoutes search,
      DefinitionRoutes definitions,
      IssuerRoutes issuers,
      PublicUrls urls,
      OperatorSettings operator) {
    this.store = Objects.requireNonNull(store, "store");
    this.records = Objects.requireNonNull(records, "records");
    this.search = Objects.requireNonNull(search, "search");
    this.definitions = Objects.requireNonNull(definitions, "definitions");
    this.issuers = Objects.requireNonNull(issuers, "issuers");
    this.urls = Objects.requireNonNull(urls, "urls");
    this.operator = Objects.requireNonNull(operator, "operator");
  }

  /**
   * Registers the pages and the static files.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/", page(this::home));
    routes.get("/profiles", page(this::profiles));
    routes.get("/profiles/{hex}", page(this::profile));
    routes.get("/definitions", page(this::definitionList));
    routes.get("/definitions/{hex}", page(this::definition));
    routes.get("/issuers", page(this::issuerList));
    routes.get("/issuers/entry", page(this::issuer));
    routes.get("/reports", page(this::reports));
    routes.get("/reports/{hex}", page(this::report));
    routes.get("/digests/{hex}", page(this::digest));
    StaticFiles.register(routes);
  }

  /** Marks the request as a page (HTML errors) and sets the headers of AC-3. */
  private Handler page(Handler handler) {
    return ctx -> {
      ctx.attribute(ErrorPage.ATTRIBUTE, errorPage);
      securityHeaders(ctx);
      handler.handle(ctx);
    };
  }

  /**
   * The headers of every page (AC-3): CSP, {@code nosniff}; no cookie is ever set.
   *
   * @param ctx the request
   */
  public static void securityHeaders(Context ctx) {
    ctx.header("Content-Security-Policy", CSP);
    ctx.header("X-Content-Type-Options", "nosniff");
    ctx.header("Referrer-Policy", "same-origin");
  }

  private Layout layout(String title, @Nullable String section) {
    return new Layout(title, section, operator, urls);
  }

  private void html(Context ctx, int status, String template, Object view) {
    ctx.status(status);
    ctx.contentType("text/html; charset=utf-8");
    ctx.result(renderer.render(template, view));
  }

  // --- home ---

  private void home(Context ctx) {
    html(ctx, 200, "home.jte", new Views.HomeView(layout("Home", null)));
  }

  // --- lists ---

  private static QueryParameters query(Context ctx) {
    return QueryParameters.parse(ctx.queryString()).withoutEmpty();
  }

  private Views.Pager pager(String path, String filterQuery, int limit, @Nullable String next) {
    if (next == null) {
      return new Views.Pager(null);
    }
    return new Views.Pager(
        urls.url(
            path + "?" + filterQuery + "limit=" + limit + "&cursor=" + PublicUrls.encode(next)));
  }

  private void profiles(Context ctx) {
    QueryParameters query = query(ctx);
    SearchRoutes.ProfileQuery parsed = SearchRoutes.parseProfiles(query);
    ProfilePage page = search.profiles(parsed);
    ProfileFilter filter = parsed.filter();
    html(
        ctx,
        200,
        "profiles.jte",
        new Views.ProfilesView(
            layout("Profiles", "profiles"),
            filter.purpose(),
            filter.definition(),
            filter.definitionDigest(),
            filter.includeWithdrawn(),
            page.items().stream().map(this::profileRow).toList(),
            pager("/profiles", parsed.filterQuery(), parsed.limit(), page.next())));
  }

  private Views.ProfileRow profileRow(ProfileItem item) {
    return new Views.ProfileRow(
        item.name(),
        item.id(),
        item.version(),
        item.purposeId(),
        urls.url("/profiles/" + item.digest().hex()),
        Fmt.time(item.withdrawnAt()));
  }

  private void definitionList(Context ctx) {
    DefinitionRoutes.DefinitionQuery parsed = DefinitionRoutes.parse(query(ctx));
    DefinitionPage page = definitions.page(parsed);
    List<Views.DefinitionRow> rows = new ArrayList<>();
    for (DefinitionItem item : page.items()) {
      rows.add(
          new Views.DefinitionRow(
              item.name(),
              item.id(),
              item.version(),
              item.kind(),
              urls.url("/definitions/" + item.digest().hex()),
              Fmt.time(item.withdrawnAt())));
    }
    html(
        ctx,
        200,
        "definitions.jte",
        new Views.DefinitionsView(
            layout("Definitions", "definitions"),
            parsed.filter().kind(),
            parsed.filter().prefix(),
            parsed.filter().includeWithdrawn(),
            rows,
            pager("/definitions", parsed.filterQuery(), parsed.limit(), page.next())));
  }

  private void issuerList(Context ctx) {
    IssuerRoutes.IssuerQuery parsed = IssuerRoutes.parse(query(ctx));
    IssuerPage page = issuers.page(parsed);
    List<Views.IssuerRow> rows = new ArrayList<>();
    for (IssuerEntry entry : page.entries()) {
      rows.add(
          new Views.IssuerRow(
              entry.issuer(),
              issuerHref(entry.issuer()),
              Objects.requireNonNull(Fmt.time(entry.lastReportAt())),
              entry.reportCount()));
    }
    html(
        ctx,
        200,
        "issuers.jte",
        new Views.IssuersView(
            layout("Issuers", "issuers"),
            parsed.filter().kind() == IssuerFilter.Kind.PREFIX ? parsed.filter().value() : null,
            rows,
            pager("/issuers", parsed.filterQuery(), parsed.limit(), page.next())));
  }

  private String issuerHref(String issuer) {
    return urls.url("/issuers/entry?issuer=" + PublicUrls.encode(issuer));
  }

  private void reports(Context ctx) {
    QueryParameters query = query(ctx);
    SearchRoutes.ReportQuery parsed = SearchRoutes.parseReports(query);
    ReportPage page = search.reports(parsed);
    List<Views.ReportRow> rows = new ArrayList<>();
    for (ReportItem item : page.items()) {
      List<String> matches = new ArrayList<>();
      if (parsed.withProfile()) {
        item.matches().forEach(i -> matches.add(page.requirementIds().get(i)));
      }
      rows.add(
          new Views.ReportRow(
              urls.url("/reports/" + item.digest().hex()),
              item.id(),
              item.subject().snapshotId(),
              item.issuer(),
              issuerHref(item.issuer()),
              Objects.requireNonNull(Fmt.time(item.issuedAt())),
              Objects.requireNonNull(Fmt.time(item.validFrom())),
              Fmt.time(item.validUntil()),
              item.equivocation(),
              matches,
              Fmt.time(item.withdrawnAt())));
    }
    Map<String, String> given = parsed.given();
    Views.ReportFilters filters =
        new Views.ReportFilters(
            given.get("snapshotId"),
            given.get("assetId"),
            given.get("representationId"),
            given.get("digest"),
            given.get("digestKind"),
            given.get("issuer"),
            given.get("definition"),
            given.get("definitionDigest"),
            // shown as typed, not as the canonical form the API compares
            query.first("parameters"),
            given.get("profile"),
            given.get("profileDigest"),
            "include".equals(given.get("withdrawn")));
    html(
        ctx,
        200,
        "reports.jte",
        new Views.ReportsView(
            layout("Reports", "reports"),
            filters,
            parsed.withProfile(),
            rows,
            pager("/reports", parsed.filterQuery(), parsed.limit(), page.next())));
  }

  // --- detail pages ---

  private static Sha256 pathDigest(Context ctx) {
    return Sha256.parse(ctx.pathParam("hex"))
        .orElseThrow(() ->
            new ProblemException(
                ProblemCode.INVALID_DIGEST,
                "The digest must be 64 lowercase hexadecimal characters."));
  }

  /** The held artifact of the path, or 404 / 410 as the metadata endpoint answers. */
  private Artifact held(Context ctx) {
    Sha256 digest = pathDigest(ctx);
    Optional<Artifact> found = store.find(digest);
    if (found.isPresent()) {
      return found.get();
    }
    Optional<Tombstone> tombstone = store.tombstone(digest);
    if (tombstone.isPresent()) {
      throw Problems.deleted(tombstone.get(), 410);
    }
    throw new ProblemException(
        ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this digest.");
  }

  /**
   * The page of a digest by its type.
   *
   * @param type the artifact type
   * @param hex the digest
   * @return the path, e.g. {@code /profiles/<hex>}
   */
  static String typedPath(ArtifactType type, String hex) {
    return switch (type) {
      case REPORT -> "/reports/" + hex;
      case PROFILE -> "/profiles/" + hex;
      case DEFINITION -> "/definitions/" + hex;
      default -> "/digests/" + hex;
    };
  }

  /** EC-10, AC-18: {@code 303} to the page of the digest's type unless it is the expected one. */
  private boolean redirected(Context ctx, Artifact artifact, @Nullable ArtifactType expected) {
    String path = typedPath(artifact.type(), artifact.digest().hex());
    boolean generic = path.startsWith("/digests/");
    if (expected == null ? generic : artifact.type() == expected) {
      return false;
    }
    ctx.status(303);
    ctx.header("Location", urls.url(path));
    return true;
  }

  private Views.Held heldView(Artifact artifact) {
    Sha256 digest = artifact.digest();
    return new Views.Held(
        digest.hex(),
        artifact.type().specName(),
        artifact.mediaType(),
        Fmt.size(artifact.size()),
        Objects.requireNonNull(Fmt.time(artifact.storedAt())),
        store.publisherLabel(digest).orElse(null),
        Fmt.time(store.withdrawnAt(digest).orElse(null)),
        urls.artifactBytes(digest.hex()));
  }

  /** The stored bytes of a database artifact (at most 1 MiB), as the byte endpoint reads them. */
  private byte[] bytes(Artifact artifact) {
    try (InputStream in = store.open(artifact)) {
      return in.readAllBytes();
    } catch (BlobNotFoundException e) {
      // Deleted since it was found (PROJ-12)
      Optional<Tombstone> tombstone = store.tombstone(artifact.digest());
      if (tombstone.isPresent()) {
        throw Problems.deleted(tombstone.get(), 410);
      }
      throw new ProblemException(
          ProblemCode.ARTIFACT_BYTES_MISSING, "The bytes of this artifact are missing.");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static JsonNode parse(String json) {
    try {
      return JSON.readTree(json);
    } catch (JacksonException e) {
      // Stored documents were checked when they were stored; show an empty structure otherwise
      return JSON.createObjectNode();
    }
  }

  private static @Nullable String text(JsonNode node, String name) {
    JsonNode value = node.path(name);
    return value.isString() ? value.asString() : null;
  }

  private static String indented(JsonNode node) {
    return JsonText.indent(JSON.writeValueAsString(node));
  }

  private Views.Versions versions(String id, Sha256 current) {
    VersionsPage page = store.versions(id, null, DETAIL_LIMIT);
    List<Views.VersionRow> rows = new ArrayList<>();
    for (ArtifactRef ref : page.refs()) {
      Artifact artifact = ref.artifact();
      String hex = artifact.digest().hex();
      rows.add(
          new Views.VersionRow(
              ref.version(),
              hex,
              urls.url(typedPath(artifact.type(), hex)),
              Objects.requireNonNull(Fmt.time(artifact.storedAt())),
              Fmt.time(ref.withdrawnAt()),
              artifact.digest().equals(current)));
    }
    String more =
        page.next() == null ? null : urls.url("/v1/artifacts?id=" + PublicUrls.encode(id));
    return new Views.Versions(rows, more);
  }

  private DocumentSummary summary(Artifact artifact) {
    return store
        .summary(artifact.digest())
        .orElseThrow(() ->
            new ProblemException(
                ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this digest."));
  }

  private void profile(Context ctx) {
    Artifact artifact = held(ctx);
    if (redirected(ctx, artifact, ArtifactType.PROFILE)) {
      return;
    }
    DocumentSummary summary = summary(artifact);
    JsonNode document = parse(new String(bytes(artifact), StandardCharsets.UTF_8));
    List<Views.RequirementRow> requirements = new ArrayList<>();
    for (JsonNode requirement : document.path("requirements")) {
      JsonNode statement = requirement.path("statement");
      JsonNode pin = statement.path("definition");
      String pinHex = String.valueOf(text(pin.path("digest"), "value"));
      requirements.add(
          new Views.RequirementRow(
              String.valueOf(text(requirement, "id")),
              text(requirement, "description"),
              String.valueOf(text(pin, "id")),
              pinHex,
              urls.url("/definitions/" + pinHex),
              indented(statement.path("parameters")),
              condition(requirement.path("condition"))));
    }
    html(
        ctx,
        200,
        "profile.jte",
        new Views.ProfileView(
            layout(summary.name(), "profiles"),
            heldView(artifact),
            summary.id(),
            summary.version(),
            summary.name(),
            Objects.requireNonNullElse(summary.purposeId(), ""),
            text(document.path("purpose"), "description"),
            requirements,
            versions(summary.id(), artifact.digest()),
            urls.url("/reports")));
  }

  /** A requirement condition as text: {@code operator expected (type)}, otherwise its JSON. */
  static @Nullable String condition(JsonNode condition) {
    if (condition.isMissingNode() || condition.isNull()) {
      return null;
    }
    String operator = text(condition, "operator");
    JsonNode expected = condition.path("expected");
    if (operator != null && expected.isObject() && expected.has("value")) {
      JsonNode value = expected.get("value");
      String shown = value.isString() ? value.asString() : JSON.writeValueAsString(value);
      String type = text(expected, "type");
      return operator + " " + shown + (type == null ? "" : " (" + type + ")");
    }
    return JSON.writeValueAsString(condition);
  }

  private void definition(Context ctx) {
    Artifact artifact = held(ctx);
    if (redirected(ctx, artifact, ArtifactType.DEFINITION)) {
      return;
    }
    DocumentSummary summary = summary(artifact);
    JsonNode document = parse(new String(bytes(artifact), StandardCharsets.UTF_8));
    List<Views.Member> members = new ArrayList<>();
    member(members, document, "description", "Description", false);
    member(members, document, "assessedProperty", "Assessed property", false);
    member(members, document, "interpretation", "Interpretation", false);
    member(members, document, "valueType", "Value type", true);
    member(members, document, "unit", "Unit", true);
    JsonNode schema = document.path("parameterSchema");
    String hex = artifact.digest().hex();
    Map<String, String> given = new LinkedHashMap<>();
    given.put("definition", summary.id());
    given.put("definitionDigest", hex);
    SearchRoutes.ProfileQuery pinning =
        new SearchRoutes.ProfileQuery(
            new ProfileFilter(null, summary.id(), hex, false), given, DETAIL_LIMIT, null);
    ProfilePage profiles = search.profiles(pinning);
    String filter = "definition=" + PublicUrls.encode(summary.id()) + "&definitionDigest=" + hex;
    html(
        ctx,
        200,
        "definition.jte",
        new Views.DefinitionView(
            layout(summary.name(), "definitions"),
            heldView(artifact),
            summary.id(),
            summary.version(),
            summary.name(),
            Objects.requireNonNullElse(summary.kind(), ""),
            members,
            schema.isMissingNode() ? null : indented(schema),
            versions(summary.id(), artifact.digest()),
            profiles.items().stream().map(this::profileRow).toList(),
            profiles.next() == null ? null : urls.url("/profiles?" + filter),
            urls.url("/reports?" + filter)));
  }

  private static void member(
      List<Views.Member> members, JsonNode document, String name, String label, boolean mono) {
    JsonNode value = document.path(name);
    if (value.isString()) {
      members.add(new Views.Member(label, value.asString(), mono));
    } else if (!value.isMissingNode() && !value.isNull()) {
      members.add(new Views.Member(label, JSON.writeValueAsString(value), true));
    }
  }

  private void issuer(Context ctx) {
    QueryParameters query = query(ctx);
    if (query.all("issuer").isEmpty()) {
      throw new ProblemException(ProblemCode.MISSING_PARAMETER, "The parameter issuer is missing.");
    }
    IssuerRoutes.IssuerQuery parsed = IssuerRoutes.parse(query);
    List<IssuerEntry> entries = issuers.page(parsed).entries();
    if (entries.isEmpty()) {
      throw new ProblemException(
          ProblemCode.ISSUER_NOT_FOUND, "The issuer directory does not list this issuer.");
    }
    IssuerEntry entry = entries.get(0);
    List<Views.KidRow> kids = new ArrayList<>();
    for (KidUse use : entry.kids()) {
      kids.add(
          new Views.KidRow(
              use.kid(),
              Objects.requireNonNull(Fmt.time(use.firstReportAt())),
              Objects.requireNonNull(Fmt.time(use.lastReportAt()))));
    }
    html(
        ctx,
        200,
        "issuer.jte",
        new Views.IssuerView(
            layout("Issuer", "issuers"),
            entry.issuer(),
            entry.jwksUrl(),
            Objects.requireNonNull(Fmt.time(entry.firstReportAt())),
            Objects.requireNonNull(Fmt.time(entry.lastReportAt())),
            entry.reportCount(),
            kids,
            entry.kidsTruncated(),
            urls.url("/reports?issuer=" + PublicUrls.encode(entry.issuer()))));
  }

  private void report(Context ctx) {
    Artifact artifact = held(ctx);
    if (redirected(ctx, artifact, ArtifactType.REPORT)) {
      return;
    }
    Sha256 digest = artifact.digest();
    ReportInfo info =
        records
            .find(digest)
            .orElseThrow(() ->
                new ProblemException(
                    ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this digest."));
    String payload = payload(bytes(artifact));
    JsonNode credential = parse(payload);
    JsonNode report = credential.path("credentialSubject").path("offReport");
    JsonNode subject = report.path("subject");
    Views.Binding binding =
        new Views.Binding(
            text(subject, "assetId"),
            text(subject, "representationId"),
            text(subject, "snapshotId"),
            text(subject, "digestKind"),
            text(subject.path("digest"), "algorithm"),
            text(subject.path("digest"), "value"));
    List<Views.Member> times = new ArrayList<>();
    time(times, "issuedAt", text(report, "issuedAt"));
    time(times, "validFrom", text(credential, "validFrom"));
    time(times, "validUntil", text(credential, "validUntil"));
    time(times, "Assessment endedAt", text(report.path("assessment"), "endedAt"));
    List<Views.StatementRow> statements = new ArrayList<>();
    for (JsonNode record : report.path("assertions")) {
      JsonNode pin = record.path("definition");
      String pinHex = String.valueOf(text(pin.path("digest"), "value"));
      statements.add(
          new Views.StatementRow(
              text(record, "id"),
              text(record, "kind"),
              String.valueOf(text(pin, "id")),
              pinHex,
              urls.url("/definitions/" + pinHex),
              indented(record.path("parameters")),
              result(record),
              record.path("details").isMissingNode() ? null : indented(record.path("details"))));
    }
    List<Views.RefRow> refs = new ArrayList<>();
    JsonNode method = report.path("assessment").path("method");
    if (method.isObject()) {
      refs.add(ref("method", method));
    }
    for (JsonNode evidence : report.path("evidence")) {
      String label = text(evidence, "id");
      refs.add(ref(label == null ? "evidence" : "evidence " + label, evidence.path("resource")));
    }
    List<Views.VariantRow> variants = new ArrayList<>();
    String moreVariants = null;
    if (info.equivocation()) {
      VersionsPage versions = store.versions(info.id(), null, DETAIL_LIMIT);
      for (ArtifactRef ref : versions.refs()) {
        Sha256 other = ref.artifact().digest();
        if (other.equals(digest) || ref.artifact().type() != ArtifactType.REPORT) {
          continue;
        }
        Optional<ReportInfo> otherInfo = records.find(other);
        if (otherInfo.isPresent() && otherInfo.get().issuer().equals(info.issuer())) {
          variants.add(
              new Views.VariantRow(
                  other.hex(),
                  urls.url("/reports/" + other.hex()),
                  Objects.requireNonNull(Fmt.time(ref.artifact().storedAt()))));
        }
      }
      if (versions.next() != null) {
        moreVariants = urls.url("/v1/artifacts?id=" + PublicUrls.encode(info.id()));
      }
    }
    html(
        ctx,
        200,
        "report.jte",
        new Views.ReportView(
            layout("Report", "reports"),
            heldView(artifact),
            info.id(),
            info.issuer(),
            issuerHref(info.issuer()),
            info.kid(),
            binding,
            times,
            statements,
            refs,
            JsonText.indent(payload),
            info.equivocation(),
            variants,
            moreVariants));
  }

  /**
   * What an assertion record found, as the record states it: the value with its type and unit, the
   * members of the result (the outcome of a test), the execution status. Plain text, no judgement.
   */
  static List<Views.Member> result(JsonNode record) {
    List<Views.Member> members = new ArrayList<>();
    JsonNode value = record.path("value");
    if (value.isObject()) {
      JsonNode inner = value.path("value");
      if (!inner.isMissingNode()) {
        String type = text(value, "type");
        String shown = inner.isString() ? inner.asString() : JSON.writeValueAsString(inner);
        members.add(
            new Views.Member("value", type == null ? shown : shown + " (" + type + ")", false));
      }
      String unit = text(value, "unit");
      if (unit != null) {
        members.add(new Views.Member("unit", unit, true));
      }
    } else if (!value.isMissingNode()) {
      members.add(new Views.Member("value", scalar(value), false));
    }
    JsonNode result = record.path("result");
    if (result.isObject()) {
      for (var entry : result.properties()) {
        members.add(new Views.Member(entry.getKey(), scalar(entry.getValue()), false));
      }
    } else if (!result.isMissingNode()) {
      members.add(new Views.Member("result", scalar(result), false));
    }
    String status = text(record, "executionStatus");
    if (status != null) {
      members.add(new Views.Member("executionStatus", status, false));
    }
    return members;
  }

  private static String scalar(JsonNode node) {
    return node.isString() ? node.asString() : JSON.writeValueAsString(node);
  }

  private static void time(List<Views.Member> times, String label, @Nullable String value) {
    if (value != null) {
      times.add(new Views.Member(label, value, false));
    }
  }

  /** The JSON payload of a compact JWS, decoded from base64url. */
  static String payload(byte[] jws) {
    String compact = new String(jws, StandardCharsets.US_ASCII).strip();
    String[] parts = compact.split("\\.", -1);
    if (parts.length != 3) {
      return "{}";
    }
    try {
      return new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return "{}";
    }
  }

  /** An {@code ArtifactRef} of a report, linked when the catalogue holds the digest (EC-7). */
  private Views.RefRow ref(String role, JsonNode pin) {
    String id = Objects.requireNonNullElse(text(pin, "id"), "");
    String algorithm = Objects.requireNonNullElse(text(pin.path("digest"), "algorithm"), "");
    String value = Objects.requireNonNullElse(text(pin.path("digest"), "value"), "");
    String href = null;
    if (Sha256.ALGORITHM.equals(algorithm)) {
      Optional<Sha256> digest = Sha256.parse(value);
      if (digest.isPresent() && store.find(digest.get()).isPresent()) {
        href = urls.url("/digests/" + value);
      }
    }
    return new Views.RefRow(role, id, algorithm, value, href);
  }

  private void digest(Context ctx) {
    Artifact artifact = held(ctx);
    if (redirected(ctx, artifact, null)) {
      return;
    }
    List<String> ids = store.ids(artifact.digest(), ArtifactRoutes.MAX_IDS + 1);
    html(
        ctx,
        200,
        "digest.jte",
        new Views.DigestView(
            layout("Artifact " + artifact.type().specName(), null),
            heldView(artifact),
            ids.stream().limit(ArtifactRoutes.MAX_IDS).toList(),
            ids.size() > ArtifactRoutes.MAX_IDS));
  }

  // --- errors ---

  private void writeError(Context ctx, ProblemException problem) {
    int status = problem.status();
    ctx.attribute(Problems.CODE_ATTRIBUTE, problem.code());
    securityHeaders(ctx);
    ctx.header("Cache-Control", "no-store");
    Map<String, String> members = problem.members();
    String title =
        switch (status) {
          case 400 -> "Request not accepted";
          case 404 -> "Not found";
          case 410 -> "Deleted";
          default -> "Error";
        };
    html(
        ctx,
        status,
        "error.jte",
        new Views.ErrorView(
            layout(title, null),
            status,
            problem.code().name(),
            problem.detail(),
            members.get("deletedAt"),
            members.get("reason")));
  }
}
