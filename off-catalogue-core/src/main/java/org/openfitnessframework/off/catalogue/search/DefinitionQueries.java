package org.openfitnessframework.off.catalogue.search;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The SQL of the definitions list (PROJ-15 AC-1), in one place so that the {@code EXPLAIN} tests
 * run exactly these statements. The published versions of definitions are read in id order from a
 * partial index (by kind, then id, with the kind filter); the storage time comes from the primary
 * key of {@code artifact_id}. The withdrawal mark is a copy on the row itself (as on the search
 * rows of PROJ-12), so that hiding withdrawn definitions is a condition on the rows read in index
 * order.
 */
final class DefinitionQueries {

  private DefinitionQueries() {}

  private static final String SELECT =
      "SELECT v.id, v.digest, i.stored_at, v.version, v.name, v.kind, v.withdrawn_at"
          + " FROM published_version v"
          + " JOIN artifact_id i ON i.id = v.id AND i.digest = v.digest"
          + " WHERE v.artifact_type = 'definition'";

  private static final String ORDER = " ORDER BY v.id, i.stored_at, v.digest LIMIT ?";

  /**
   * The statement of one page.
   *
   * @param filter the filters
   * @param after the cursor position, or null for the first page
   * @param limit the most rows to read
   * @return the statement and its parameters
   */
  static SearchQueries.Sql page(
      DefinitionFilter filter, @Nullable DefinitionCursor after, int limit) {
    StringBuilder sql = new StringBuilder(SELECT);
    List<Object> params = new ArrayList<>();
    String kind = filter.kind();
    if (kind != null) {
      sql.append(" AND v.kind = ?");
      params.add(kind);
    }
    String prefix = filter.prefix();
    if (prefix != null) {
      sql.append(" AND v.id >= ?");
      params.add(prefix);
      String upper = filter.upperBound();
      if (upper != null) {
        sql.append(" AND v.id < ?");
        params.add(upper);
      }
    }
    if (!filter.includeWithdrawn()) {
      sql.append(" AND v.withdrawn_at IS NULL");
    }
    if (after != null) {
      sql.append(" AND v.id >= ? AND (v.id > ? OR (i.stored_at, v.digest) > (?, ?))");
      params.add(after.id());
      params.add(after.id());
      params.add(OffsetDateTime.ofInstant(after.storedAt(), ZoneOffset.UTC));
      params.add(after.digest().hex());
    }
    sql.append(ORDER);
    params.add(limit);
    return new SearchQueries.Sql(sql.toString(), params);
  }
}
