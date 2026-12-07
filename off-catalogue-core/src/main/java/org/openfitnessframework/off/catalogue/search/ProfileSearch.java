package org.openfitnessframework.off.catalogue.search;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;

/**
 * The profile search (PROJ-8 AC-16): one keyset page of the profiles that serve a purpose and/or
 * pin a definition, newest stored first, then by digest.
 */
public final class ProfileSearch {

  private final Jdbi jdbi;

  /**
   * Creates the search.
   *
   * @param dataSource the catalogue database (migrated)
   */
  public ProfileSearch(DataSource dataSource) {
    this.jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
  }

  /**
   * One page of profiles.
   *
   * @param filter the filters
   * @param cursor the cursor of the previous page, or null for the first page
   * @param limit the page size, 1 to {@link ReportSearch#MAX_PAGE_SIZE}
   * @return the page
   * @throws InvalidSearchCursorException if the cursor is malformed or was made for other filters
   */
  public ProfilePage page(ProfileFilter filter, @Nullable String cursor, int limit) {
    Objects.requireNonNull(filter, "filter");
    if (limit < 1 || limit > ReportSearch.MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("limit must be 1 to " + ReportSearch.MAX_PAGE_SIZE);
    }
    String fingerprint = filter.fingerprint();
    SearchCursor after = cursor == null ? null : SearchCursor.decode(cursor, fingerprint);
    return jdbi.inTransaction(
        TransactionIsolationLevel.REPEATABLE_READ,
        handle -> {
          handle.execute(SearchQueries.NO_PARALLEL);
          SearchQueries.Sql sql = SearchQueries.profiles(filter, after, limit + 1);
          List<ReportSearch.Position> rows =
              ReportSearch.query(handle, sql).map((rs, ctx) -> ReportSearch.position(rs)).list();
          boolean more = rows.size() > limit;
          List<ReportSearch.Position> page = more ? rows.subList(0, limit) : rows;
          List<ProfileItem> items = items(handle, page);
          String next = null;
          if (more) {
            ReportSearch.Position last = page.get(page.size() - 1);
            next = new SearchCursor(last.storedAt(), last.digest()).encode(fingerprint);
          }
          return new ProfilePage(items, next);
        });
  }

  private record Row(
      String id, String version, String name, String purposeId, @Nullable Instant withdrawnAt) {}

  private static List<ProfileItem> items(Handle handle, List<ReportSearch.Position> page) {
    if (page.isEmpty()) {
      return List.of();
    }
    String[] digests = page.stream().map(p -> p.digest().hex()).toArray(String[]::new);
    Map<String, Row> rows = new HashMap<>();
    handle
        .createQuery(SearchQueries.PROFILE_DETAILS)
        .bindArray(0, String.class, (Object[]) digests)
        .map((rs, ctx) -> {
          Row row =
              new Row(
                  rs.getString("id"),
                  rs.getString("version"),
                  rs.getString("name"),
                  rs.getString("purpose_id"),
                  ReportSearch.instantOrNull(rs, "withdrawn_at"));
          rows.put(rs.getString("digest"), row);
          return row;
        })
        .list();
    Map<String, List<ProfileItem.DefinitionRef>> definitions = new HashMap<>();
    handle
        .createQuery(SearchQueries.PROFILE_DEFINITIONS)
        .bindArray(0, String.class, (Object[]) digests)
        .map((rs, ctx) -> {
          ProfileItem.DefinitionRef ref =
              new ProfileItem.DefinitionRef(
                  rs.getString("definition_id"),
                  rs.getString("definition_algorithm"),
                  rs.getString("definition_digest"));
          definitions.computeIfAbsent(rs.getString("digest"), k -> new ArrayList<>()).add(ref);
          return ref;
        })
        .list();
    List<ProfileItem> items = new ArrayList<>(page.size());
    for (ReportSearch.Position position : page) {
      String digest = position.digest().hex();
      Row row = rows.get(digest);
      if (row == null) {
        throw new IllegalStateException("A listed profile has no index row.");
      }
      items.add(
          new ProfileItem(
              position.digest(),
              row.id(),
              row.version(),
              row.name(),
              row.purposeId(),
              definitions.getOrDefault(digest, List.of()),
              row.withdrawnAt()));
    }
    return items;
  }
}
