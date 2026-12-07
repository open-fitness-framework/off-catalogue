package org.openfitnessframework.off.catalogue.issuer;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.Query;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The issuer directory (PROJ-9). Entries are created and updated by {@link #recordReport}, inside
 * the transaction that stores a new report row (PROJ-7), and recalculated by {@link #forgetReport}
 * only when a legal deletion erases a report row (PROJ-12); a request reads them and counts
 * nothing.
 */
public final class IssuerDirectory {

  /** The most entries on one page. */
  public static final int MAX_PAGE_SIZE = 1000;

  /** The most keys listed per entry. */
  public static final int MAX_KIDS = 100;

  private final Jdbi jdbi;

  /**
   * Creates the directory.
   *
   * @param dataSource the catalogue database (migrated)
   */
  public IssuerDirectory(DataSource dataSource) {
    this.jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
  }

  /**
   * One page of entries, sorted by issuer URI in byte order.
   *
   * @param filter which issuers
   * @param cursor the cursor of the previous page, or null for the first page
   * @param limit the page size, 1 to {@link #MAX_PAGE_SIZE}
   * @return the page
   * @throws InvalidIssuerCursorException if the cursor is malformed or was made for another filter
   */
  public IssuerPage page(IssuerFilter filter, @Nullable String cursor, int limit) {
    Objects.requireNonNull(filter, "filter");
    if (limit < 1 || limit > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("limit must be 1 to " + MAX_PAGE_SIZE);
    }
    String after = cursor == null ? null : IssuerCursor.decode(cursor, filter);
    String value = filter.value();
    if (value != null && value.indexOf('\0') >= 0) {
      // No stored issuer contains a NUL (and PostgreSQL text cannot hold one)
      return new IssuerPage(List.of(), null);
    }
    List<Row> rows =
        jdbi.withHandle(handle -> {
          Query query =
              handle
                  .createQuery(sql(filter, after))
                  .define(Jdbis.QUERY_ATTRIBUTE, "IssuerDirectory.list");
          List<String> values = boundValues(filter, after);
          for (int i = 0; i < values.size(); i++) {
            query.bind(i, values.get(i));
          }
          query.bind(values.size(), limit + 1);
          return query.map((rs, ctx) -> row(rs)).list();
        });
    boolean more = rows.size() > limit;
    List<Row> page = more ? rows.subList(0, limit) : rows;
    Map<String, List<KidUse>> kids = kids(page);
    List<IssuerEntry> entries = new ArrayList<>(page.size());
    for (Row row : page) {
      List<KidUse> used = kids.getOrDefault(row.issuer(), List.of());
      boolean truncated = used.size() > MAX_KIDS;
      entries.add(
          new IssuerEntry(
              row.issuer(),
              row.firstReportAt(),
              row.lastReportAt(),
              row.reportCount(),
              truncated ? used.subList(0, MAX_KIDS) : used,
              truncated));
    }
    String next = more ? IssuerCursor.encode(page.get(page.size() - 1).issuer(), filter) : null;
    return new IssuerPage(entries, next);
  }

  /** The SQL of a filter and cursor. */
  static String sql(IssuerFilter filter, @Nullable String after) {
    return switch (filter.kind()) {
      case ALL -> after == null ? IssuerQueries.PAGE_FIRST : IssuerQueries.PAGE_AFTER;
      case ISSUER -> after == null ? IssuerQueries.EXACT : IssuerQueries.EXACT_AFTER;
      case PREFIX -> {
        boolean bounded = IssuerFilter.upperBound(Objects.requireNonNull(filter.value())) != null;
        if (after == null) {
          yield bounded ? IssuerQueries.RANGE_FIRST : IssuerQueries.FROM_FIRST;
        }
        yield bounded ? IssuerQueries.RANGE_AFTER : IssuerQueries.PAGE_AFTER;
      }
    };
  }

  /** The values bound before the limit, in the order of {@link #sql}. */
  static List<String> boundValues(IssuerFilter filter, @Nullable String after) {
    List<String> values = new ArrayList<>(2);
    String value = filter.value();
    switch (filter.kind()) {
      case ALL -> {
        if (after != null) {
          values.add(after);
        }
      }
      case ISSUER -> {
        values.add(Objects.requireNonNull(value));
        if (after != null) {
          values.add(after);
        }
      }
      case PREFIX -> {
        String prefix = Objects.requireNonNull(value);
        values.add(after == null ? prefix : after);
        String upper = IssuerFilter.upperBound(prefix);
        if (upper != null) {
          values.add(upper);
        }
      }
    }
    return values;
  }

  private record Row(
      String issuer, Instant firstReportAt, Instant lastReportAt, long reportCount) {}

  private static Row row(ResultSet rs) throws SQLException {
    return new Row(
        rs.getString("issuer"),
        instant(rs, "first_report_at"),
        instant(rs, "last_report_at"),
        rs.getLong("report_count"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, OffsetDateTime.class).toInstant();
  }

  /** Up to {@link #MAX_KIDS} + 1 keys of each issuer of a page, newest use first. */
  private Map<String, List<KidUse>> kids(List<Row> page) {
    Map<String, List<KidUse>> kids = new HashMap<>();
    if (page.isEmpty()) {
      return kids;
    }
    String[] issuers = page.stream().map(Row::issuer).toArray(String[]::new);
    jdbi.useHandle(handle ->
        handle
            .createQuery(IssuerQueries.KIDS_OF)
            .bindArray(0, String.class, (Object[]) issuers)
            .bind(1, MAX_KIDS + 1)
            .map((rs, ctx) -> {
              String issuer = rs.getString("issuer");
              KidUse use =
                  new KidUse(
                      rs.getString("kid"),
                      instant(rs, "first_report_at"),
                      instant(rs, "last_report_at"));
              kids.computeIfAbsent(issuer, k -> new ArrayList<>()).add(use);
              return use;
            })
            .list());
    return kids;
  }

  /**
   * Records a newly stored report digest; runs inside the transaction that wrote its report row,
   * right after the row.
   *
   * <p>The issuer is listed (or updated), and its key use with it. The report count grows only if
   * the series (issuer + id) holds no other digest. Two ingests of one series are serialised by the
   * caller (PROJ-7's advisory lock), so the second one sees the first.
   *
   * @param handle the transaction
   * @param report the new report row
   */
  public static void recordReport(Handle handle, StoredReport report) {
    Objects.requireNonNull(report, "report");
    boolean newId =
        handle
            .createQuery(IssuerQueries.ID_IS_NEW)
            .bind(0, report.series())
            .bind(1, report.digest().hex())
            .mapTo(Boolean.class)
            .one();
    OffsetDateTime at = OffsetDateTime.ofInstant(report.storedAt(), ZoneOffset.UTC);
    handle
        .createUpdate(IssuerQueries.UPSERT_ENTRY)
        .bind(0, report.issuer())
        .bind(1, at)
        .bind(2, at)
        .bind(3, newId ? 1L : 0L)
        .execute();
    handle
        .createUpdate(IssuerQueries.UPSERT_KID)
        .bind(0, report.issuer())
        .bind(1, kidKey(report.kid()))
        .bind(2, report.kid())
        .bind(3, at)
        .bind(4, at)
        .execute();
  }

  /**
   * Recalculates an issuer after one of its report rows was erased by a legal deletion (PROJ-12);
   * runs inside the deletion's transaction, right after the report row is gone, with the series
   * locked by the caller. The entry ends up as if the report had never been stored: the report
   * count drops if no other digest of the same issuer + id remains, the times and the key use are
   * read again from the remaining reports, and an issuer without reports is no longer listed.
   *
   * @param handle the transaction
   * @param issuer the credential {@code issuer} of the erased report
   * @param kid the {@code kid} of the erased report
   * @param series the series key of issuer + id (PROJ-7)
   */
  public static void forgetReport(Handle handle, String issuer, String kid, String series) {
    String kidKey = kidKey(kid);
    Times kidTimes =
        times(
            handle.createQuery(IssuerQueries.KID_TIMES).bind(0, issuer).bind(1, kid).bind(2, kid));
    if (kidTimes == null) {
      handle.createUpdate(IssuerQueries.DELETE_KID).bind(0, issuer).bind(1, kidKey).execute();
    } else {
      handle
          .createUpdate(IssuerQueries.UPDATE_KID)
          .bind(0, kidTimes.first())
          .bind(1, kidTimes.last())
          .bind(2, issuer)
          .bind(3, kidKey)
          .execute();
    }
    Times issuerTimes = times(handle.createQuery(IssuerQueries.ISSUER_TIMES).bind(0, issuer));
    if (issuerTimes == null) {
      handle.createUpdate(IssuerQueries.DELETE_KIDS).bind(0, issuer).execute();
      handle.createUpdate(IssuerQueries.DELETE_ENTRY).bind(0, issuer).execute();
      return;
    }
    boolean idGone =
        handle
            .createQuery(IssuerQueries.SERIES_IS_EMPTY)
            .bind(0, series)
            .mapTo(Boolean.class)
            .one();
    handle
        .createUpdate(IssuerQueries.UPDATE_ENTRY)
        .bind(0, issuerTimes.first())
        .bind(1, issuerTimes.last())
        .bind(2, idGone ? 1L : 0L)
        .bind(3, issuer)
        .execute();
  }

  private record Times(OffsetDateTime first, OffsetDateTime last) {}

  /** The first and last time of a min/max query, or null if no row is left. */
  private static @Nullable Times times(Query query) {
    return query
        .map((rs, ctx) -> {
          OffsetDateTime first = rs.getObject("first_at", OffsetDateTime.class);
          OffsetDateTime last = rs.getObject("last_at", OffsetDateTime.class);
          return first == null || last == null
              ? Optional.<Times>empty()
              : Optional.of(new Times(first, last));
        })
        .one()
        .orElse(null);
  }

  /**
   * A newly stored report row, as the directory needs it.
   *
   * @param digest the report digest
   * @param issuer the credential {@code issuer}
   * @param kid the {@code kid} of the protected header
   * @param series the series key of issuer + id (PROJ-7)
   * @param storedAt the storage time of the report row
   */
  public record StoredReport(
      Sha256 digest, String issuer, String kid, String series, Instant storedAt) {}

  /**
   * The key of a {@code kid} in the directory: SHA-256 (hex) of its UTF-8 bytes.
   *
   * @param kid the kid
   * @return 64 lowercase hex characters
   */
  static String kidKey(String kid) {
    return Sha256.of(kid.getBytes(StandardCharsets.UTF_8)).hex();
  }
}
