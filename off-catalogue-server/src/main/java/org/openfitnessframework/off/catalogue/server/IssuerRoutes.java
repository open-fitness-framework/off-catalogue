package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.issuer.InvalidIssuerCursorException;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.issuer.IssuerEntry;
import org.openfitnessframework.off.catalogue.issuer.IssuerFilter;
import org.openfitnessframework.off.catalogue.issuer.IssuerPage;
import org.openfitnessframework.off.catalogue.issuer.KidUse;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /v1/issuers} (PROJ-9): the issuer directory, public, sorted by issuer URI with keyset
 * pages. Translates between HTTP and {@link IssuerDirectory}; listing implies no trust.
 */
public final class IssuerRoutes {

  /** Default page size. */
  public static final int DEFAULT_LIMIT = 100;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final IssuerDirectory directory;
  private final PublicUrls urls;

  /**
   * Creates the routes.
   *
   * @param directory the issuer directory
   * @param urls builder of the URLs handed out
   */
  public IssuerRoutes(IssuerDirectory directory, PublicUrls urls) {
    this.directory = Objects.requireNonNull(directory, "directory");
    this.urls = Objects.requireNonNull(urls, "urls");
  }

  /**
   * Registers the endpoint.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/v1/issuers", this::issuers);
  }

  /**
   * The checked parameters of a directory request.
   *
   * @param filter the filter
   * @param limit the page size
   * @param cursor the cursor, or null for the first page
   */
  public record IssuerQuery(IssuerFilter filter, int limit, @Nullable String cursor) {

    /**
     * The filter as the start of a query string.
     *
     * @return {@code issuer=…&}, {@code prefix=…&} or empty
     */
    public String filterQuery() {
      return IssuerRoutes.filterQuery(filter);
    }
  }

  /**
   * Checks the parameters of a directory request as {@code GET /v1/issuers} does.
   *
   * @param query the parameters
   * @return the checked request
   * @throws ProblemException with the problem code of the first refused value
   */
  public static IssuerQuery parse(QueryParameters query) {
    boolean hasIssuer = !query.all("issuer").isEmpty();
    boolean hasPrefix = !query.all("prefix").isEmpty();
    if (hasIssuer && hasPrefix) {
      throw new ProblemException(
          ProblemCode.CONFLICTING_FILTERS, "Give either issuer or prefix, not both.");
    }
    IssuerFilter filter = filter(query);
    int limit = ArtifactRoutes.limit(query);
    String cursor = ArtifactRoutes.single(query, "cursor", ProblemCode.INVALID_CURSOR);
    if (cursor != null && cursor.isEmpty()) {
      throw new ProblemException(ProblemCode.INVALID_CURSOR, "The cursor is invalid.");
    }
    return new IssuerQuery(filter, limit, cursor);
  }

  /**
   * One page of the directory, as {@code GET /v1/issuers} reads it.
   *
   * @param query the checked request
   * @return the page
   * @throws ProblemException {@code INVALID_CURSOR} for a cursor of other filters
   */
  public IssuerPage page(IssuerQuery query) {
    try {
      return directory.page(query.filter(), query.cursor(), query.limit());
    } catch (InvalidIssuerCursorException e) {
      throw new ProblemException(
          ProblemCode.INVALID_CURSOR, "The cursor is malformed or belongs to other filters.");
    }
  }

  private void issuers(Context ctx) {
    IssuerQuery parsed = parse(QueryParameters.parse(ctx.queryString()));
    IssuerFilter filter = parsed.filter();
    int limit = parsed.limit();
    IssuerPage page = page(parsed);
    ObjectNode body = JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    for (IssuerEntry entry : page.entries()) {
      items.add(entry(entry));
    }
    String next = page.next();
    if (next != null) {
      String url =
          urls.url("/v1/issuers?" + filterQuery(filter) + "limit=" + limit + "&cursor=")
              + PublicUrls.encode(next);
      body.put("next", url);
      ctx.header("Link", "<" + url + ">; rel=\"next\"");
    }
    ctx.status(200).contentType("application/json").result(JSON.writeValueAsBytes(body));
  }

  private static IssuerFilter filter(QueryParameters query) {
    String issuer = ArtifactRoutes.single(query, "issuer", ProblemCode.INVALID_ISSUER);
    if (issuer != null) {
      if (!IssuerFilter.isValidIssuer(issuer)) {
        throw new ProblemException(
            ProblemCode.INVALID_ISSUER,
            "issuer must be an absolute URI of at most "
                + IssuerFilter.MAX_LENGTH
                + " characters.");
      }
      return IssuerFilter.issuer(issuer);
    }
    String prefix = ArtifactRoutes.single(query, "prefix", ProblemCode.INVALID_PREFIX);
    if (prefix != null) {
      if (!IssuerFilter.isValidPrefix(prefix)) {
        throw new ProblemException(
            ProblemCode.INVALID_PREFIX,
            "prefix must be 1 to " + IssuerFilter.MAX_LENGTH + " characters.");
      }
      return IssuerFilter.prefix(prefix);
    }
    return IssuerFilter.all();
  }

  /** The filter as the start of a query string: {@code issuer=…&}, {@code prefix=…&} or empty. */
  private static String filterQuery(IssuerFilter filter) {
    @Nullable String value = filter.value();
    return switch (filter.kind()) {
      case ALL -> "";
      case ISSUER -> "issuer=" + PublicUrls.encode(Objects.requireNonNull(value)) + "&";
      case PREFIX -> "prefix=" + PublicUrls.encode(Objects.requireNonNull(value)) + "&";
    };
  }

  private static ObjectNode entry(IssuerEntry entry) {
    ObjectNode node = JSON.createObjectNode();
    node.put("issuer", entry.issuer());
    node.put("jwksUrl", entry.jwksUrl());
    node.put("firstReportAt", DateTimeFormatter.ISO_INSTANT.format(entry.firstReportAt()));
    node.put("lastReportAt", DateTimeFormatter.ISO_INSTANT.format(entry.lastReportAt()));
    node.put("reportCount", entry.reportCount());
    ArrayNode kids = node.putArray("kids");
    for (KidUse use : entry.kids()) {
      ObjectNode kid = kids.addObject();
      kid.put("kid", use.kid());
      kid.put("firstReportAt", DateTimeFormatter.ISO_INSTANT.format(use.firstReportAt()));
      kid.put("lastReportAt", DateTimeFormatter.ISO_INSTANT.format(use.lastReportAt()));
    }
    node.put("kidsTruncated", entry.kidsTruncated());
    return node;
  }
}
