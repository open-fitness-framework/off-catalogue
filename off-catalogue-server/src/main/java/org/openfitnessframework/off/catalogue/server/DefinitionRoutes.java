package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.search.DefinitionFilter;
import org.openfitnessframework.off.catalogue.search.DefinitionItem;
import org.openfitnessframework.off.catalogue.search.DefinitionPage;
import org.openfitnessframework.off.catalogue.search.DefinitionSearch;
import org.openfitnessframework.off.catalogue.search.InvalidSearchCursorException;
import org.openfitnessframework.off.catalogue.store.Sha256;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /v1/definitions} (PROJ-15 AC-1): the held assertion definitions, public, sorted by id
 * in byte order, then storage time and digest, with keyset pages. Translates between HTTP and
 * {@link DefinitionSearch}; being listed says nothing about validity or fitness.
 */
public final class DefinitionRoutes {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final DefinitionSearch search;
  private final PublicUrls urls;

  /**
   * Creates the routes.
   *
   * @param search the definitions list
   * @param urls builder of the URLs handed out
   */
  public DefinitionRoutes(DefinitionSearch search, PublicUrls urls) {
    this.search = Objects.requireNonNull(search, "search");
    this.urls = Objects.requireNonNull(urls, "urls");
  }

  /**
   * Registers the endpoint.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/v1/definitions", this::definitions);
  }

  /**
   * The checked parameters of a {@code GET /v1/definitions} request.
   *
   * @param filter the filters
   * @param given the given filter values in the order of the next link
   * @param limit the page size
   * @param cursor the cursor, or null for the first page
   */
  public record DefinitionQuery(
      DefinitionFilter filter, Map<String, String> given, int limit, @Nullable String cursor) {

    /** Copies the map. */
    public DefinitionQuery {
      given = Collections.unmodifiableMap(new LinkedHashMap<>(given));
    }

    /**
     * The filters as the start of a query string.
     *
     * @return each {@code name=value} (percent-encoded) followed by {@code &}
     */
    public String filterQuery() {
      return SearchRoutes.query(given);
    }
  }

  /**
   * Checks the parameters as {@code GET /v1/definitions} does.
   *
   * @param query the parameters
   * @return the checked request
   * @throws ProblemException with the problem code of the first refused value
   */
  public static DefinitionQuery parse(QueryParameters query) {
    Map<String, String> given = new LinkedHashMap<>();
    String kind = ArtifactRoutes.single(query, "kind", ProblemCode.INVALID_FILTER);
    if (kind != null) {
      if (!DefinitionFilter.isValidKind(kind)) {
        throw new ProblemException(ProblemCode.INVALID_FILTER, "kind must be test or measurement.");
      }
      given.put("kind", kind);
    }
    String prefix = ArtifactRoutes.single(query, "prefix", ProblemCode.INVALID_PREFIX);
    if (prefix != null) {
      if (!DefinitionFilter.isValidPrefix(prefix)) {
        throw new ProblemException(
            ProblemCode.INVALID_PREFIX,
            "prefix must be 1 to " + DefinitionFilter.MAX_PREFIX_LENGTH + " characters.");
      }
      given.put("prefix", prefix);
    }
    boolean includeWithdrawn = SearchRoutes.withdrawn(query, given);
    int limit = ArtifactRoutes.limit(query);
    String cursor = ArtifactRoutes.single(query, "cursor", ProblemCode.INVALID_CURSOR);
    if (cursor != null && cursor.isEmpty()) {
      throw new ProblemException(ProblemCode.INVALID_CURSOR, "The cursor is invalid.");
    }
    return new DefinitionQuery(
        new DefinitionFilter(kind, prefix, includeWithdrawn), given, limit, cursor);
  }

  /**
   * One page of definitions, as {@code GET /v1/definitions} reads it.
   *
   * @param query the checked request
   * @return the page
   * @throws ProblemException {@code INVALID_CURSOR} for a cursor of other filters
   */
  public DefinitionPage page(DefinitionQuery query) {
    try {
      return search.page(query.filter(), query.cursor(), query.limit());
    } catch (InvalidSearchCursorException e) {
      throw new ProblemException(
          ProblemCode.INVALID_CURSOR, "The cursor is malformed or belongs to other filters.");
    }
  }

  private void definitions(Context ctx) {
    DefinitionQuery query = parse(QueryParameters.parse(ctx.queryString()));
    DefinitionPage page = page(query);
    ObjectNode body = JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    for (DefinitionItem item : page.items()) {
      ObjectNode node = items.addObject();
      node.put("id", item.id());
      ObjectNode digest = node.putObject("digest");
      digest.put("algorithm", Sha256.ALGORITHM);
      digest.put("value", item.digest().hex());
      node.put("href", urls.artifactBytes(item.digest().hex()));
      node.put("version", item.version());
      node.put("name", item.name());
      node.put("kind", item.kind());
      Instant withdrawnAt = item.withdrawnAt();
      if (withdrawnAt != null) {
        node.put("withdrawnAt", DateTimeFormatter.ISO_INSTANT.format(withdrawnAt));
      }
    }
    String next = page.next();
    if (next != null) {
      String url =
          urls.url("/v1/definitions?" + query.filterQuery() + "limit=" + query.limit() + "&cursor=")
              + PublicUrls.encode(next);
      body.put("next", url);
      ctx.header("Link", "<" + url + ">; rel=\"next\"");
    }
    ctx.status(200).contentType("application/json").result(JSON.writeValueAsBytes(body));
  }
}
