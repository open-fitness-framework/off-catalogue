package org.openfitnessframework.off.catalogue.search;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.jdbi.v3.core.Jdbi;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The definitions list (PROJ-15 AC-1): one keyset page of the published assertion definitions,
 * sorted by {@code id} in byte order, then by storage time and digest.
 */
public final class DefinitionSearch {

  private final Jdbi jdbi;

  /**
   * Creates the list.
   *
   * @param dataSource the catalogue database (migrated)
   */
  public DefinitionSearch(DataSource dataSource) {
    this.jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
  }

  /**
   * One page of definitions.
   *
   * @param filter the filters
   * @param cursor the cursor of the previous page, or null for the first page
   * @param limit the page size, 1 to {@link ReportSearch#MAX_PAGE_SIZE}
   * @return the page
   * @throws InvalidSearchCursorException if the cursor is malformed or was made for other filters
   */
  public DefinitionPage page(DefinitionFilter filter, @Nullable String cursor, int limit) {
    Objects.requireNonNull(filter, "filter");
    if (limit < 1 || limit > ReportSearch.MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("limit must be 1 to " + ReportSearch.MAX_PAGE_SIZE);
    }
    String fingerprint = filter.fingerprint();
    DefinitionCursor after = cursor == null ? null : DefinitionCursor.decode(cursor, fingerprint);
    List<DefinitionItem> rows =
        jdbi.inTransaction(handle -> {
          handle.execute(SearchQueries.NO_PARALLEL);
          return ReportSearch.query(handle, DefinitionQueries.page(filter, after, limit + 1))
              .map((rs, ctx) -> item(rs))
              .list();
        });
    if (rows.size() <= limit) {
      return new DefinitionPage(rows, null);
    }
    List<DefinitionItem> page = rows.subList(0, limit);
    DefinitionItem last = page.get(page.size() - 1);
    return new DefinitionPage(
        page, new DefinitionCursor(last.id(), last.storedAt(), last.digest()).encode(fingerprint));
  }

  private static DefinitionItem item(ResultSet rs) throws SQLException {
    return new DefinitionItem(
        rs.getString("id"),
        new Sha256(rs.getString("digest")),
        rs.getObject("stored_at", OffsetDateTime.class).toInstant(),
        rs.getString("version"),
        rs.getString("name"),
        rs.getString("kind"),
        ReportSearch.instantOrNull(rs, "withdrawn_at"));
  }
}
