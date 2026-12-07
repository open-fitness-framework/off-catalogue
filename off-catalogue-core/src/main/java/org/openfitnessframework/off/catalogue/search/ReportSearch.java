package org.openfitnessframework.off.catalogue.search;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.Query;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.ArtifactDeletedException;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Tombstone;

/**
 * The report search (PROJ-8): one keyset page of the reports that match a {@link ReportFilter},
 * newest stored first, then by digest. Reads only the search indexes and PROJ-7's report rows;
 * never an outcome, value or execution status, so negative reports are listed like any other.
 */
public final class ReportSearch {

  /** The most items on one page. */
  public static final int MAX_PAGE_SIZE = 1000;

  /** The most statements listed per item. */
  public static final int MAX_STATEMENTS = 100;

  private final Jdbi jdbi;

  /**
   * Creates the search.
   *
   * @param dataSource the catalogue database (migrated)
   */
  public ReportSearch(DataSource dataSource) {
    this.jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
  }

  /**
   * One page of reports.
   *
   * @param filter the filters
   * @param cursor the cursor of the previous page, or null for the first page
   * @param limit the page size, 1 to {@link #MAX_PAGE_SIZE}
   * @return the page
   * @throws InvalidSearchCursorException if the cursor is malformed or was made for other filters
   * @throws ProfileNotFoundException if the filter names a profile the catalogue does not hold
   * @throws ArtifactDeletedException if the filter names a legally deleted digest
   */
  public ReportPage page(ReportFilter filter, @Nullable String cursor, int limit) {
    Objects.requireNonNull(filter, "filter");
    if (limit < 1 || limit > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("limit must be 1 to " + MAX_PAGE_SIZE);
    }
    String fingerprint = filter.fingerprint();
    SearchCursor after = cursor == null ? null : SearchCursor.decode(cursor, fingerprint);
    // One snapshot for the profile's requirements, the page and its details
    return jdbi.inTransaction(
        TransactionIsolationLevel.REPEATABLE_READ,
        handle -> {
          handle.execute(SearchQueries.NO_PARALLEL);
          List<String> requirementIds = new ArrayList<>();
          List<String> searched = searchedKeys(handle, filter, requirementIds);
          if (searched != null && searched.isEmpty()) {
            return new ReportPage(List.of(), null, requirementIds);
          }
          List<String> keys =
              searched == null ? List.of() : List.copyOf(new LinkedHashSet<>(searched));
          SearchQueries.Sql sql = SearchQueries.reports(filter, keys, after, limit + 1);
          List<Position> rows = query(handle, sql).map((rs, ctx) -> position(rs)).list();
          boolean more = rows.size() > limit;
          List<Position> page = more ? rows.subList(0, limit) : rows;
          List<ReportItem> items = items(handle, page, searched == null ? List.of() : searched);
          String next = null;
          if (more) {
            Position last = page.get(page.size() - 1);
            next = new SearchCursor(last.storedAt(), last.digest()).encode(fingerprint);
          }
          return new ReportPage(items, next, requirementIds);
        });
  }

  /**
   * The statement keys searched, one per requirement or body statement in order; null if the filter
   * has no statement list.
   */
  private static @Nullable List<String> searchedKeys(
      Handle handle, ReportFilter filter, List<String> requirementIds) {
    String profileId = filter.profileId();
    Sha256 profileDigest = filter.profileDigest();
    if (profileId != null && profileDigest != null) {
      boolean held =
          handle
              .createQuery(SearchQueries.PROFILE_HELD)
              .bind(0, profileId)
              .bind(1, profileDigest.hex())
              .mapTo(Boolean.class)
              .one();
      if (!held) {
        // PROJ-12: a deleted profile answers with its tombstone, any other with "not found"
        handle
            .createQuery(SearchQueries.TOMBSTONE)
            .bind(0, profileDigest.hex())
            .map((rs, ctx) ->
                new Tombstone(
                    profileDigest,
                    ArtifactType.fromSpecName(rs.getString("artifact_type")).orElseThrow(),
                    instant(rs, "deleted_at"),
                    DeletionReason.fromCategory(rs.getString("reason")).orElseThrow()))
            .findOne()
            .ifPresent(tombstone -> {
              throw new ArtifactDeletedException(tombstone);
            });
        throw new ProfileNotFoundException();
      }
      List<String> keys = new ArrayList<>();
      handle
          .createQuery(SearchQueries.PROFILE_REQUIREMENTS)
          .bind(0, profileDigest.hex())
          .map((rs, ctx) -> {
            requirementIds.add(rs.getString("requirement_id"));
            keys.add(rs.getString("statement_key"));
            return 0;
          })
          .list();
      return keys;
    }
    if (filter.statements().isEmpty()) {
      return null;
    }
    return filter.statements().stream().map(IndexedStatement::statementKey).toList();
  }

  static Query query(Handle handle, SearchQueries.Sql sql) {
    Query query =
        handle.createQuery(sql.text()).define(Jdbis.QUERY_ATTRIBUTE, "ReportSearch.search");
    List<Object> params = sql.params();
    for (int i = 0; i < params.size(); i++) {
      Object value = params.get(i);
      if (value instanceof String[] array) {
        query.bindArray(i, String.class, (Object[]) array);
      } else {
        query.bind(i, value);
      }
    }
    return query;
  }

  /** Digest and storage time of a listed item. */
  record Position(Sha256 digest, Instant storedAt) {}

  static Position position(ResultSet rs) throws SQLException {
    return new Position(
        new Sha256(rs.getString("digest")),
        rs.getObject("stored_at", OffsetDateTime.class).toInstant());
  }

  private static List<ReportItem> items(Handle handle, List<Position> page, List<String> searched) {
    if (page.isEmpty()) {
      return List.of();
    }
    String[] digests = page.stream().map(p -> p.digest().hex()).toArray(String[]::new);
    Map<String, Row> rows = new HashMap<>();
    handle
        .createQuery(SearchQueries.REPORT_DETAILS)
        .bindArray(0, String.class, (Object[]) digests)
        .map((rs, ctx) -> {
          Row row = row(rs);
          rows.put(row.digest(), row);
          return row;
        })
        .list();
    Map<String, List<IndexedStatement>> statements = new HashMap<>();
    handle
        .createQuery(SearchQueries.REPORT_STATEMENTS)
        .bindArray(0, String.class, (Object[]) digests)
        .bind(1, MAX_STATEMENTS)
        .map((rs, ctx) -> {
          IndexedStatement s =
              new IndexedStatement(
                  rs.getString("definition_id"),
                  rs.getString("definition_algorithm"),
                  rs.getString("definition_digest"),
                  rs.getString("parameters"));
          statements.computeIfAbsent(rs.getString("digest"), k -> new ArrayList<>()).add(s);
          return s;
        })
        .list();
    Map<String, Set<String>> matched = new HashMap<>();
    if (!searched.isEmpty()) {
      String[] keys = new LinkedHashSet<>(searched).toArray(String[]::new);
      handle
          .createQuery(SearchQueries.REPORT_MATCHES)
          .bindArray(0, String.class, (Object[]) digests)
          .bindArray(1, String.class, (Object[]) keys)
          .map((rs, ctx) -> {
            matched
                .computeIfAbsent(rs.getString("digest"), k -> new HashSet<>())
                .add(rs.getString("statement_key"));
            return 0;
          })
          .list();
    }
    List<ReportItem> items = new ArrayList<>(page.size());
    for (Position position : page) {
      String digest = position.digest().hex();
      Row row = rows.get(digest);
      if (row == null) {
        // The page query and the details read the same snapshot
        throw new IllegalStateException("A listed report has no index row.");
      }
      Set<String> has = matched.getOrDefault(digest, Set.of());
      List<Integer> matches = new ArrayList<>();
      for (int i = 0; i < searched.size(); i++) {
        if (has.contains(searched.get(i))) {
          matches.add(i);
        }
      }
      items.add(
          new ReportItem(
              position.digest(),
              row.id(),
              row.issuer(),
              row.kid(),
              row.equivocation(),
              row.subject(),
              row.issuedAt(),
              row.validFrom(),
              row.validUntil(),
              row.assessmentEndedAt(),
              statements.getOrDefault(digest, List.of()),
              row.statementCount() > MAX_STATEMENTS,
              matches,
              row.withdrawnAt()));
    }
    return items;
  }

  private record Row(
      String digest,
      String id,
      String issuer,
      String kid,
      boolean equivocation,
      ReportItem.Subject subject,
      Instant issuedAt,
      Instant validFrom,
      @Nullable Instant validUntil,
      Instant assessmentEndedAt,
      int statementCount,
      @Nullable Instant withdrawnAt) {}

  private static Row row(ResultSet rs) throws SQLException {
    OffsetDateTime validUntil = rs.getObject("valid_until", OffsetDateTime.class);
    return new Row(
        rs.getString("digest"),
        rs.getString("id"),
        rs.getString("issuer"),
        rs.getString("kid"),
        rs.getBoolean("equivocation"),
        new ReportItem.Subject(
            rs.getString("asset_id"),
            rs.getString("representation_id"),
            rs.getString("snapshot_id"),
            rs.getString("digest_kind"),
            rs.getString("subject_digest_algorithm"),
            rs.getString("subject_digest")),
        instant(rs, "issued_at"),
        instant(rs, "valid_from"),
        validUntil == null ? null : validUntil.toInstant(),
        instant(rs, "assessment_ended_at"),
        rs.getInt("statement_count"),
        instantOrNull(rs, "withdrawn_at"));
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, OffsetDateTime.class).toInstant();
  }

  static @Nullable Instant instantOrNull(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
