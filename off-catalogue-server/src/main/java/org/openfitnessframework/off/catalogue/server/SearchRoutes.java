package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.search.InvalidSearchCursorException;
import org.openfitnessframework.off.catalogue.search.ProfileFilter;
import org.openfitnessframework.off.catalogue.search.ProfileItem;
import org.openfitnessframework.off.catalogue.search.ProfileNotFoundException;
import org.openfitnessframework.off.catalogue.search.ProfilePage;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportFilter;
import org.openfitnessframework.off.catalogue.search.ReportItem;
import org.openfitnessframework.off.catalogue.search.ReportPage;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.server.upload.LimitedUpload;
import org.openfitnessframework.off.catalogue.server.upload.UploadTooLargeException;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.Statement;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.util.RawValue;

/**
 * The search endpoints (PROJ-8), all public reads: {@code GET /v1/reports}, {@code POST
 * /v1/reports/search} (writes nothing, so it needs no token) and {@code GET /v1/profiles}.
 * Translates between HTTP and {@link ReportSearch} / {@link ProfileSearch}. The results are
 * candidates for an evaluation; nothing here reads or says anything about outcomes, validity or
 * trust.
 */
public final class SearchRoutes {

  /** Default page size. */
  public static final int DEFAULT_LIMIT = 100;

  /** The largest {@code POST /v1/reports/search} body: 256 KiB. */
  public static final int MAX_BODY_BYTES = 256 * 1024;

  /** The longest id or URI value of a filter, in characters. */
  public static final int MAX_VALUE_LENGTH = 2048;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The members a search body may have. */
  private static final Set<String> BODY_MEMBERS =
      Set.of(
          "statements",
          "assetId",
          "representationId",
          "snapshotId",
          "digestKind",
          "digest",
          "issuer",
          "limit",
          "cursor",
          "withdrawn");

  private final ReportSearch reports;
  private final ProfileSearch profiles;
  private final PublicUrls urls;

  /**
   * Creates the routes.
   *
   * @param reports the report search
   * @param profiles the profile search
   * @param urls builder of the URLs handed out
   */
  public SearchRoutes(ReportSearch reports, ProfileSearch profiles, PublicUrls urls) {
    this.reports = Objects.requireNonNull(reports, "reports");
    this.profiles = Objects.requireNonNull(profiles, "profiles");
    this.urls = Objects.requireNonNull(urls, "urls");
  }

  /**
   * Registers the endpoints.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/v1/reports", this::listReports);
    routes.post("/v1/reports/search", this::searchReports);
    routes.get("/v1/profiles", this::listProfiles);
  }

  // --- GET /v1/reports ---

  /**
   * The checked parameters of a {@code GET /v1/reports} request.
   *
   * @param filter the filters
   * @param given the given filter values in the order of the next link
   * @param limit the page size
   * @param cursor the cursor, or null for the first page
   * @param withProfile whether a profile is searched (the items name the matched requirements)
   */
  public record ReportQuery(
      ReportFilter filter,
      Map<String, String> given,
      int limit,
      @Nullable String cursor,
      boolean withProfile) {

    /** Copies the map. */
    public ReportQuery {
      given = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(given));
    }

    /**
     * The filters as the start of a query string.
     *
     * @return each {@code name=value} (percent-encoded) followed by {@code &}
     */
    public String filterQuery() {
      return query(given);
    }
  }

  /**
   * Checks the parameters of a report search as {@code GET /v1/reports} does.
   *
   * @param query the parameters
   * @return the checked request
   * @throws ProblemException with the problem code of the first refused value
   */
  public static ReportQuery parseReports(QueryParameters query) {
    // The filters in the order of the next link
    Map<String, String> given = new LinkedHashMap<>();
    String assetId = value(query, "assetId", ProblemCode.INVALID_FILTER, given);
    String representationId = value(query, "representationId", ProblemCode.INVALID_FILTER, given);
    String snapshotId = value(query, "snapshotId", ProblemCode.INVALID_FILTER, given);
    String digestKind =
        digestKind(ArtifactRoutes.single(query, "digestKind", ProblemCode.INVALID_DIGEST_KIND));
    String digest = digest(query, "digest");
    if (digestKind != null && digest == null) {
      throw new ProblemException(
          ProblemCode.MISSING_PARAMETER, "digestKind is accepted only together with digest.");
    }
    putIfPresent(given, "digestKind", digestKind);
    putIfPresent(given, "digest", digest);
    String issuer = value(query, "issuer", ProblemCode.INVALID_ISSUER, given);
    String definition = value(query, "definition", ProblemCode.INVALID_ARTIFACT_ID, given);
    String definitionDigest = digest(query, "definitionDigest");
    String parameters = parameters(query);
    if ((definitionDigest != null || parameters != null) && definition == null) {
      throw new ProblemException(
          ProblemCode.MISSING_PARAMETER,
          "definitionDigest and parameters are accepted only together with definition.");
    }
    putIfPresent(given, "definitionDigest", definitionDigest);
    putIfPresent(given, "parameters", parameters);
    String profile = value(query, "profile", ProblemCode.INVALID_ARTIFACT_ID, given);
    String profileDigest = digest(query, "profileDigest");
    if ((profile == null) != (profileDigest == null)) {
      throw new ProblemException(
          ProblemCode.MISSING_PARAMETER, "profile and profileDigest go together.");
    }
    putIfPresent(given, "profileDigest", profileDigest);
    boolean includeWithdrawn = withdrawn(query, given);
    int limit = ArtifactRoutes.limit(query);
    String cursor = cursor(ArtifactRoutes.single(query, "cursor", ProblemCode.INVALID_CURSOR));
    ReportFilter filter =
        ReportFilter.builder()
            .assetId(assetId)
            .representationId(representationId)
            .snapshotId(snapshotId)
            .subjectDigest(digestKind, digest)
            .issuer(issuer)
            .definition(definition, definitionDigest, parameters)
            .profile(profile, profileDigest == null ? null : new Sha256(profileDigest))
            .includeWithdrawn(includeWithdrawn)
            .build();
    return new ReportQuery(filter, given, limit, cursor, profile != null);
  }

  /**
   * One page of a report search, as {@code GET /v1/reports} reads it.
   *
   * @param query the checked request
   * @return the page
   * @throws ProblemException {@code INVALID_CURSOR} or {@code PROFILE_NOT_FOUND}
   */
  public ReportPage reports(ReportQuery query) {
    try {
      return reports.page(query.filter(), query.cursor(), query.limit());
    } catch (InvalidSearchCursorException e) {
      throw invalidCursor();
    } catch (ProfileNotFoundException e) {
      throw new ProblemException(
          ProblemCode.PROFILE_NOT_FOUND,
          "The catalogue holds no profile with this id and profileDigest.");
    }
  }

  private void listReports(Context ctx) {
    ReportQuery parsed = parseReports(QueryParameters.parse(ctx.queryString()));
    ReportPage page = reports(parsed);
    ObjectNode body = reportPage(page, parsed.withProfile() ? Matches.REQUIREMENTS : Matches.NONE);
    String next = page.next();
    if (next != null) {
      String url =
          urls.url("/v1/reports?" + parsed.filterQuery() + "limit=" + parsed.limit() + "&cursor=")
              + PublicUrls.encode(next);
      body.put("next", url);
      ctx.header("Link", "<" + url + ">; rel=\"next\"");
    }
    answer(ctx, body);
  }

  /** The values of {@code withdrawn} (PROJ-12): {@code exclude} (default) and {@code include}. */
  private static final String EXCLUDE = "exclude";

  private static final String INCLUDE = "include";

  /** {@code withdrawn=exclude|include}, once; whether withdrawn items are listed. */
  static boolean withdrawn(QueryParameters query, Map<String, String> given) {
    String value = ArtifactRoutes.single(query, "withdrawn", ProblemCode.INVALID_WITHDRAWN);
    if (value == null) {
      return false;
    }
    if (!value.equals(EXCLUDE) && !value.equals(INCLUDE)) {
      throw new ProblemException(
          ProblemCode.INVALID_WITHDRAWN, "withdrawn must be exclude or include.");
    }
    given.put("withdrawn", value);
    return value.equals(INCLUDE);
  }

  /** A single filter value: 1 to 2048 characters, not repeated, decodable. */
  private static @Nullable String value(
      QueryParameters query, String name, ProblemCode invalid, Map<String, String> given) {
    String value = ArtifactRoutes.single(query, name, invalid);
    if (value == null) {
      return null;
    }
    if (!isValidValue(value)) {
      throw new ProblemException(
          invalid, name + " must be 1 to " + MAX_VALUE_LENGTH + " characters.");
    }
    given.put(name, value);
    return value;
  }

  private static boolean isValidValue(String value) {
    return !value.isEmpty()
        && value.codePointCount(0, value.length()) <= MAX_VALUE_LENGTH
        && value.indexOf('\0') < 0;
  }

  private static @Nullable String digestKind(@Nullable String value) {
    if (value != null && !value.equals("content") && !value.equals("manifest")) {
      throw new ProblemException(
          ProblemCode.INVALID_DIGEST_KIND, "digestKind must be content or manifest.");
    }
    return value;
  }

  private static @Nullable String digest(QueryParameters query, String name) {
    String value = ArtifactRoutes.single(query, name, ProblemCode.INVALID_DIGEST);
    if (value != null && !Sha256.isValid(value)) {
      throw new ProblemException(
          ProblemCode.INVALID_DIGEST, name + " must be 64 lowercase hexadecimal characters.");
    }
    return value;
  }

  /** The {@code parameters} filter: a strict JSON object, returned as its JCS text. */
  private static @Nullable String parameters(QueryParameters query) {
    String value = ArtifactRoutes.single(query, "parameters", ProblemCode.INVALID_PARAMETERS);
    if (value == null) {
      return null;
    }
    Validation<JsonValue> parsed =
        OffJson.parse(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    Optional<String> jcs =
        parsed.isValid() && parsed.value() instanceof JsonObject object
            ? IndexedStatement.jcs(object)
            : Optional.empty();
    if (jcs.isEmpty()) {
      throw new ProblemException(
          ProblemCode.INVALID_PARAMETERS, "parameters must be a JSON object.");
    }
    return jcs.get();
  }

  private static @Nullable String cursor(@Nullable String cursor) {
    if (cursor != null && cursor.isEmpty()) {
      throw invalidCursor();
    }
    return cursor;
  }

  private static ProblemException invalidCursor() {
    return new ProblemException(
        ProblemCode.INVALID_CURSOR, "The cursor is malformed or belongs to other filters.");
  }

  private static void putIfPresent(Map<String, String> given, String name, @Nullable String value) {
    if (value != null) {
      given.put(name, value);
    }
  }

  /** The filters as the start of a query string, each followed by {@code &}. */
  static String query(Map<String, String> given) {
    StringBuilder query = new StringBuilder();
    given.forEach((name, value) ->
        query.append(name).append('=').append(PublicUrls.encode(value)).append('&'));
    return query.toString();
  }

  // --- POST /v1/reports/search ---

  private void searchReports(Context ctx) {
    UploadRoutes.checkContentEncoding(ctx);
    List<String> types = UploadRoutes.headers(ctx, "Content-Type");
    if (types.size() != 1 || !PublicationRoutes.isJson(types.get(0))) {
      throw new ProblemException(
          ProblemCode.UNSUPPORTED_MEDIA_TYPE,
          "The Content-Type must be application/json, optionally with charset=utf-8.");
    }
    long contentLength = ctx.req().getContentLengthLong();
    if (contentLength > MAX_BODY_BYTES) {
      throw tooLarge();
    }
    byte[] bytes = read(ctx, contentLength);
    SearchBody body = SearchBody.parse(bytes);
    ReportPage page;
    try {
      page = reports.page(body.filter(), body.cursor(), body.limit());
    } catch (InvalidSearchCursorException e) {
      throw invalidSearch(
          List.of(
              new ProblemException.Violation(
                  "INVALID_CURSOR",
                  "/cursor",
                  "the cursor is malformed or belongs to another search body")));
    }
    ObjectNode answer = reportPage(page, Matches.STATEMENTS);
    String next = page.next();
    if (next != null) {
      answer.put("next", next);
    }
    answer(ctx, answer);
  }

  private static byte[] read(Context ctx, long contentLength) {
    try {
      return new LimitedUpload(ctx.req().getInputStream(), MAX_BODY_BYTES, contentLength)
          .readAllBytes();
    } catch (UploadTooLargeException e) {
      throw tooLarge();
    } catch (IOException e) {
      // UploadAbortedException included: the client broke off or getInputStream failed
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The request body broke off.");
    }
  }

  private static ProblemException tooLarge() {
    return new ProblemException(
        ProblemCode.UPLOAD_TOO_LARGE, "A search body must not be larger than 256 KiB.");
  }

  static ProblemException invalidSearch(List<ProblemException.Violation> violations) {
    return new ProblemException(
        ProblemCode.INVALID_SEARCH, "The search body is invalid; see the violations.", violations);
  }

  /** A checked search body. */
  record SearchBody(ReportFilter filter, int limit, @Nullable String cursor) {

    /** Parses and checks a body; every problem becomes a violation. */
    static SearchBody parse(byte[] bytes) {
      Validation<JsonValue> parsed = OffJson.parse(bytes);
      if (!parsed.isValid()) {
        throw invalidSearch(violations(parsed.violations(), ""));
      }
      if (!(parsed.value() instanceof JsonObject object)) {
        throw invalidSearch(
            List.of(
                new ProblemException.Violation(
                    "NOT_AN_OBJECT", "", "the body must be a JSON object")));
      }
      List<ProblemException.Violation> violations = new ArrayList<>();
      for (String member : object.members().keySet()) {
        if (!BODY_MEMBERS.contains(member)) {
          violations.add(
              new ProblemException.Violation(
                  "UNKNOWN_MEMBER",
                  "/" + escape(member),
                  "the member " + member + " is not known"));
        }
      }
      List<IndexedStatement> statements = statements(object, violations);
      String assetId = string(object, "assetId", violations);
      String representationId = string(object, "representationId", violations);
      String snapshotId = string(object, "snapshotId", violations);
      String issuer = string(object, "issuer", violations);
      String digestKind = string(object, "digestKind", violations);
      if (digestKind != null && !digestKind.equals("content") && !digestKind.equals("manifest")) {
        violations.add(
            new ProblemException.Violation(
                "INVALID_DIGEST_KIND", "/digestKind", "digestKind must be content or manifest"));
        digestKind = null;
      }
      String digest = string(object, "digest", violations);
      if (digest != null && !Sha256.isValid(digest)) {
        violations.add(
            new ProblemException.Violation(
                "INVALID_DIGEST", "/digest", "digest must be 64 lowercase hexadecimal characters"));
        digest = null;
      }
      if (object.members().containsKey("digestKind") && !object.members().containsKey("digest")) {
        violations.add(
            new ProblemException.Violation(
                "MISSING_MEMBER", "/digest", "digestKind is accepted only together with digest"));
      }
      int limit = limit(object, violations);
      String cursor = string(object, "cursor", violations);
      String withdrawn = string(object, "withdrawn", violations);
      if (withdrawn != null && !withdrawn.equals(EXCLUDE) && !withdrawn.equals(INCLUDE)) {
        violations.add(
            new ProblemException.Violation(
                "INVALID_WITHDRAWN", "/withdrawn", "withdrawn must be exclude or include"));
      }
      if (!violations.isEmpty()) {
        throw invalidSearch(violations);
      }
      ReportFilter filter =
          ReportFilter.builder()
              .assetId(assetId)
              .representationId(representationId)
              .snapshotId(snapshotId)
              .subjectDigest(digestKind, digest)
              .issuer(issuer)
              .statements(statements)
              .includeWithdrawn(INCLUDE.equals(withdrawn))
              .build();
      return new SearchBody(filter, limit, cursor);
    }

    private static List<IndexedStatement> statements(
        JsonObject object, List<ProblemException.Violation> violations) {
      Optional<JsonValue> member = object.get("statements");
      if (member.isEmpty()) {
        violations.add(
            new ProblemException.Violation(
                "MISSING_MEMBER", "/statements", "statements is required"));
        return List.of();
      }
      if (!(member.get() instanceof JsonArray array)) {
        violations.add(
            new ProblemException.Violation(
                "NOT_AN_ARRAY", "/statements", "statements must be an array"));
        return List.of();
      }
      int size = array.elements().size();
      if (size < 1 || size > ReportFilter.MAX_STATEMENTS) {
        violations.add(
            new ProblemException.Violation(
                "STATEMENT_COUNT",
                "/statements",
                "statements must have 1 to " + ReportFilter.MAX_STATEMENTS + " items"));
        return List.of();
      }
      List<IndexedStatement> statements = new ArrayList<>(size);
      for (int i = 0; i < size; i++) {
        String pointer = "/statements/" + i;
        Validation<Statement> read = Statement.read(array.elements().get(i));
        if (!read.isValid()) {
          violations.addAll(SearchRoutes.violations(read.violations(), pointer));
          continue;
        }
        Statement statement = read.value();
        Optional<IndexedStatement> indexed =
            IndexedStatement.of(statement.definition(), statement.parameters());
        if (indexed.isEmpty()) {
          violations.add(
              new ProblemException.Violation(
                  "NOT_CANONICALISABLE",
                  pointer + "/parameters",
                  "the parameters cannot be written as JCS"));
          continue;
        }
        statements.add(indexed.get());
      }
      return statements;
    }

    private static @Nullable String string(
        JsonObject object, String name, List<ProblemException.Violation> violations) {
      Optional<JsonValue> member = object.get(name);
      if (member.isEmpty()) {
        return null;
      }
      if (!(member.get() instanceof JsonString string) || !isValidValue(string.value())) {
        violations.add(
            new ProblemException.Violation(
                "INVALID_VALUE",
                "/" + name,
                name + " must be a string of 1 to " + MAX_VALUE_LENGTH + " characters"));
        return null;
      }
      return string.value();
    }

    private static int limit(JsonObject object, List<ProblemException.Violation> violations) {
      Optional<JsonValue> member = object.get("limit");
      if (member.isEmpty()) {
        return DEFAULT_LIMIT;
      }
      if (member.get() instanceof JsonNumber number && number.isPlainInteger()) {
        BigDecimal value = number.bigDecimalValue();
        if (value.compareTo(BigDecimal.ONE) >= 0
            && value.compareTo(BigDecimal.valueOf(ReportSearch.MAX_PAGE_SIZE)) <= 0) {
          return value.intValueExact();
        }
      }
      violations.add(
          new ProblemException.Violation(
              "INVALID_LIMIT",
              "/limit",
              "limit must be an integer from 1 to " + ReportSearch.MAX_PAGE_SIZE));
      return DEFAULT_LIMIT;
    }
  }

  /** off-core's violations with their pointers placed under a prefix. */
  static List<ProblemException.Violation> violations(List<Violation> violations, String prefix) {
    List<ProblemException.Violation> list = new ArrayList<>(violations.size());
    for (Violation v : violations) {
      list.add(new ProblemException.Violation(v.code().name(), prefix + v.pointer(), v.message()));
    }
    return list;
  }

  /** A JSON Pointer reference token (RFC 6901). */
  private static String escape(String token) {
    return token.replace("~", "~0").replace("/", "~1");
  }

  // --- GET /v1/profiles ---

  /**
   * The checked parameters of a {@code GET /v1/profiles} request.
   *
   * @param filter the filters
   * @param given the given filter values in the order of the next link
   * @param limit the page size
   * @param cursor the cursor, or null for the first page
   */
  public record ProfileQuery(
      ProfileFilter filter, Map<String, String> given, int limit, @Nullable String cursor) {

    /** Copies the map. */
    public ProfileQuery {
      given = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(given));
    }

    /**
     * The filters as the start of a query string.
     *
     * @return each {@code name=value} (percent-encoded) followed by {@code &}
     */
    public String filterQuery() {
      return query(given);
    }
  }

  /**
   * Checks the parameters of a profile search as {@code GET /v1/profiles} does.
   *
   * @param query the parameters
   * @return the checked request
   * @throws ProblemException with the problem code of the first refused value
   */
  public static ProfileQuery parseProfiles(QueryParameters query) {
    Map<String, String> given = new LinkedHashMap<>();
    String purpose = value(query, "purpose", ProblemCode.INVALID_FILTER, given);
    String definition = value(query, "definition", ProblemCode.INVALID_ARTIFACT_ID, given);
    String definitionDigest = digest(query, "definitionDigest");
    if (definitionDigest != null && definition == null) {
      throw new ProblemException(
          ProblemCode.MISSING_PARAMETER,
          "definitionDigest is accepted only together with definition.");
    }
    putIfPresent(given, "definitionDigest", definitionDigest);
    boolean includeWithdrawn = withdrawn(query, given);
    int limit = ArtifactRoutes.limit(query);
    String cursor = cursor(ArtifactRoutes.single(query, "cursor", ProblemCode.INVALID_CURSOR));
    return new ProfileQuery(
        new ProfileFilter(purpose, definition, definitionDigest, includeWithdrawn),
        given,
        limit,
        cursor);
  }

  /**
   * One page of a profile search, as {@code GET /v1/profiles} reads it.
   *
   * @param query the checked request
   * @return the page
   * @throws ProblemException {@code INVALID_CURSOR}
   */
  public ProfilePage profiles(ProfileQuery query) {
    try {
      return profiles.page(query.filter(), query.cursor(), query.limit());
    } catch (InvalidSearchCursorException e) {
      throw invalidCursor();
    }
  }

  private void listProfiles(Context ctx) {
    ProfileQuery parsed = parseProfiles(QueryParameters.parse(ctx.queryString()));
    ProfilePage page = profiles(parsed);
    int limit = parsed.limit();
    ObjectNode body = JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    for (ProfileItem item : page.items()) {
      ObjectNode node = items.addObject();
      node.put("id", item.id());
      digest(node.putObject("digest"), Sha256.ALGORITHM, item.digest().hex());
      node.put("href", urls.artifactBytes(item.digest().hex()));
      node.put("version", item.version());
      node.put("name", item.name());
      node.putObject("purpose").put("id", item.purposeId());
      ArrayNode definitions = node.putArray("definitions");
      for (ProfileItem.DefinitionRef ref : item.definitions()) {
        ObjectNode pin = definitions.addObject();
        pin.put("id", ref.id());
        digest(pin.putObject("digest"), ref.algorithm(), ref.digest());
      }
      withdrawnAt(node, item.withdrawnAt());
    }
    String next = page.next();
    if (next != null) {
      String url =
          urls.url("/v1/profiles?" + parsed.filterQuery() + "limit=" + limit + "&cursor=")
              + PublicUrls.encode(next);
      body.put("next", url);
      ctx.header("Link", "<" + url + ">; rel=\"next\"");
    }
    answer(ctx, body);
  }

  // --- answers ---

  /** What {@code matches} names. */
  private enum Matches {
    /** No {@code matches} member. */
    NONE,
    /** Requirement ids of a profile. */
    REQUIREMENTS,
    /** Indexes of the statements of a search body. */
    STATEMENTS
  }

  private ObjectNode reportPage(ReportPage page, Matches matches) {
    ObjectNode body = JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    for (ReportItem item : page.items()) {
      ObjectNode node = items.addObject();
      node.put("id", item.id());
      digest(node.putObject("digest"), Sha256.ALGORITHM, item.digest().hex());
      node.put("href", urls.artifactBytes(item.digest().hex()));
      node.put("issuer", item.issuer());
      node.put("kid", item.kid());
      node.put("equivocation", item.equivocation());
      ReportItem.Subject subject = item.subject();
      ObjectNode binding = node.putObject("subject");
      binding.put("assetId", subject.assetId());
      binding.put("representationId", subject.representationId());
      binding.put("snapshotId", subject.snapshotId());
      binding.put("digestKind", subject.digestKind());
      digest(binding.putObject("digest"), subject.digestAlgorithm(), subject.digest());
      node.put("issuedAt", time(item.issuedAt()));
      node.put("validFrom", time(item.validFrom()));
      Instant validUntil = item.validUntil();
      if (validUntil != null) {
        node.put("validUntil", time(validUntil));
      }
      node.put("assessmentEndedAt", time(item.assessmentEndedAt()));
      ArrayNode statements = node.putArray("statements");
      for (IndexedStatement statement : item.statements()) {
        ObjectNode s = statements.addObject();
        ObjectNode pin = s.putObject("definition");
        pin.put("id", statement.definitionId());
        digest(pin.putObject("digest"), statement.algorithm(), statement.digest());
        // The JCS text written by off-core, exactly
        s.putRawValue("parameters", new RawValue(statement.parameters()));
      }
      node.put("statementsTruncated", item.statementsTruncated());
      if (matches == Matches.REQUIREMENTS) {
        ArrayNode list = node.putArray("matches");
        item.matches().forEach(i -> list.add(page.requirementIds().get(i)));
      } else if (matches == Matches.STATEMENTS) {
        ArrayNode list = node.putArray("matches");
        item.matches().forEach(list::add);
      }
      withdrawnAt(node, item.withdrawnAt());
    }
    return body;
  }

  /** PROJ-12 AC-6: every listed item that is withdrawn has {@code withdrawnAt}; others none. */
  private static void withdrawnAt(ObjectNode node, @Nullable Instant at) {
    if (at != null) {
      node.put("withdrawnAt", time(at));
    }
  }

  private static void digest(ObjectNode node, String algorithm, String value) {
    node.put("algorithm", algorithm);
    node.put("value", value);
  }

  private static String time(Instant instant) {
    return DateTimeFormatter.ISO_INSTANT.format(instant);
  }

  private static void answer(Context ctx, ObjectNode body) {
    ctx.status(200).contentType("application/json").result(JSON.writeValueAsBytes(body));
  }
}
