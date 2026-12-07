package org.openfitnessframework.off.catalogue.search;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The SQL of every search shape, in one place so that the {@code EXPLAIN} tests run exactly these
 * statements. Every page query reads in the order of an index ending in {@code (stored_at DESC,
 * digest)} and stops after {@code limit + 1} rows.
 */
final class SearchQueries {

  private SearchQueries() {}

  /**
   * A statement with its values in bind order; a {@code String[]} value is bound as a text array.
   *
   * @param text the SQL
   * @param params the values
   */
  record Sql(String text, List<Object> params) {
    Sql {
      params = List.copyOf(params);
    }
  }

  /**
   * Set first in every search transaction. A page reads at most {@code limit + 1} rows in index
   * order; a parallel plan only pays off for a scan of a whole table, which a search never wants,
   * and its lower cost estimate would otherwise make such a scan win against an index.
   */
  static final String NO_PARALLEL = "SET LOCAL max_parallel_workers_per_gather = 0";

  /**
   * PROJ-12: hides withdrawn items with a condition on the scanned rows themselves ({@code %s} is
   * the alias), so that every plan stays the index scan of PROJ-8.
   */
  private static final String NOT_WITHDRAWN = "%s.withdrawn_at IS NULL";

  private static final String ORDER_R = " ORDER BY r.stored_at DESC, r.digest LIMIT ?";

  /** Keyset condition: strictly after the cursor in the order (stored_at DESC, digest). */
  private static String after(String alias) {
    return alias + ".stored_at <= ? AND (" + alias + ".stored_at < ? OR " + alias + ".digest > ?)";
  }

  private static void afterParams(List<Object> params, SearchCursor cursor) {
    OffsetDateTime at = OffsetDateTime.ofInstant(cursor.storedAt(), ZoneOffset.UTC);
    params.add(at);
    params.add(at);
    params.add(cursor.digest().hex());
  }

  /**
   * The condition of the definition filter on a report statement alias, or null without one.
   *
   * @param filter the filter
   * @param alias the alias of {@code report_statement}
   * @param params receives the values
   */
  private static @Nullable String definition(
      ReportFilter filter, String alias, List<Object> params) {
    String id = filter.definition();
    if (id == null) {
      return null;
    }
    String digest = filter.definitionDigest();
    String parameters = filter.parameters();
    if (digest != null && parameters != null) {
      params.add(IndexedStatement.key(id, Sha256.ALGORITHM, digest, parameters));
      return alias + ".statement_key = ?";
    }
    if (digest != null) {
      params.add(IndexedStatement.refKey(id, Sha256.ALGORITHM, digest));
      return alias + ".ref_key = ?";
    }
    params.add(IndexedStatement.key(id));
    if (parameters != null) {
      params.add(IndexedStatement.key(parameters));
      return alias + ".definition_key = ? AND " + alias + ".parameters_key = ?";
    }
    return alias + ".definition_key = ?";
  }

  private static String hasStatement(String alias) {
    return "EXISTS (SELECT 1 FROM report_statement s WHERE s.digest = "
        + alias
        + ".digest AND s.statement_key = ANY(?::text[]))";
  }

  /**
   * The page query of a report search: digest and storage time of up to {@code fetch} reports.
   *
   * @param filter the filter
   * @param keys the distinct statement keys searched (profile or body); empty for none
   * @param cursor the position after which the page starts, or null
   * @param fetch the number of rows to read ({@code limit + 1})
   * @return the query
   */
  static Sql reports(
      ReportFilter filter, List<String> keys, @Nullable SearchCursor cursor, int fetch) {
    List<Object> params = new ArrayList<>();
    String[] keyArray = keys.toArray(String[]::new);
    if (filter.hasEntryFilter()) {
      List<String> where = new ArrayList<>();
      String assetId = filter.assetId();
      if (assetId != null) {
        where.add("r.asset_key = ?");
        params.add(IndexedStatement.key(assetId));
      }
      String representationId = filter.representationId();
      if (representationId != null) {
        where.add("r.representation_key = ?");
        params.add(IndexedStatement.key(representationId));
      }
      String snapshotId = filter.snapshotId();
      if (snapshotId != null) {
        where.add("r.snapshot_key = ?");
        params.add(IndexedStatement.key(snapshotId));
      }
      String digest = filter.digest();
      if (digest != null) {
        where.add("r.subject_digest = ? AND r.subject_digest_algorithm = ?");
        params.add(digest);
        params.add(Sha256.ALGORITHM);
        String kind = filter.digestKind();
        if (kind != null) {
          where.add("r.digest_kind = ?");
          params.add(kind);
        }
      }
      String issuer = filter.issuer();
      if (issuer != null) {
        where.add("r.issuer = ?");
        params.add(issuer);
      }
      if (cursor != null) {
        where.add(after("r"));
        afterParams(params, cursor);
      }
      if (!filter.includeWithdrawn()) {
        where.add(NOT_WITHDRAWN.formatted("r"));
      }
      List<Object> definitionParams = new ArrayList<>();
      String definition = definition(filter, "d", definitionParams);
      if (definition != null) {
        where.add(
            "EXISTS (SELECT 1 FROM report_statement d WHERE d.digest = r.digest AND "
                + definition
                + ")");
        params.addAll(definitionParams);
      }
      if (keyArray.length > 0) {
        where.add(hasStatement("r"));
        params.add(keyArray);
      }
      params.add(fetch);
      return new Sql(
          "SELECT r.digest, r.stored_at FROM report_entry r WHERE "
              + String.join(" AND ", where)
              + ORDER_R,
          params);
    }
    List<Object> definitionParams = new ArrayList<>();
    String definition = definition(filter, "d", definitionParams);
    if (definition != null) {
      List<String> where = new ArrayList<>();
      where.add(definition);
      params.addAll(definitionParams);
      if (cursor != null) {
        where.add(after("d"));
        afterParams(params, cursor);
      }
      if (!filter.includeWithdrawn()) {
        where.add(NOT_WITHDRAWN.formatted("d"));
      }
      if (keyArray.length > 0) {
        where.add(hasStatement("d"));
        params.add(keyArray);
      }
      params.add(fetch);
      // A report with several matching statements is read once: its rows are adjacent in the order
      return new Sql(
          "SELECT DISTINCT d.stored_at, d.digest FROM report_statement d WHERE "
              + String.join(" AND ", where)
              + " ORDER BY d.stored_at DESC, d.digest LIMIT ?",
          params);
    }
    if (keyArray.length > 0) {
      // Per statement key the newest rows after the cursor, then merged: at most keys x fetch rows
      params.add(keyArray);
      String inner = "s.statement_key = k.key COLLATE \"C\"";
      if (cursor != null) {
        inner += " AND " + after("s");
        afterParams(params, cursor);
      }
      if (!filter.includeWithdrawn()) {
        inner += " AND " + NOT_WITHDRAWN.formatted("s");
      }
      params.add(fetch);
      params.add(fetch);
      return new Sql(
          "SELECT c.digest, c.stored_at FROM (SELECT DISTINCT m.stored_at, m.digest"
              + " FROM unnest(?::text[]) AS k(key) CROSS JOIN LATERAL"
              + " (SELECT s.stored_at, s.digest FROM report_statement s WHERE "
              + inner
              + " ORDER BY s.stored_at DESC, s.digest LIMIT ?) m) c"
              + " ORDER BY c.stored_at DESC, c.digest LIMIT ?",
          params);
    }
    List<String> where = new ArrayList<>();
    if (cursor != null) {
      where.add(after("r"));
      afterParams(params, cursor);
    }
    if (!filter.includeWithdrawn()) {
      where.add(NOT_WITHDRAWN.formatted("r"));
    }
    params.add(fetch);
    return new Sql(
        "SELECT r.digest, r.stored_at FROM report_entry r"
            + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where))
            + ORDER_R,
        params);
  }

  // The page queries below look up each digest of a page by its key. LIMIT 1 (keys) and OFFSET 0
  // keep the planner from turning the lookups into a hash join over a whole table.

  /** The indexed fields of the reports of a page, with PROJ-7's id, kid and equivocation. */
  static final String REPORT_DETAILS =
      "SELECT x.digest, r.issuer, r.asset_id, r.representation_id, r.snapshot_id, r.digest_kind,"
          + " r.subject_digest_algorithm, r.subject_digest, r.issued_at, r.valid_from,"
          + " r.valid_until, r.assessment_ended_at, r.statement_count, r.id, r.kid,"
          + " r.equivocation, r.withdrawn_at FROM unnest(?::text[]) AS x(digest) CROSS JOIN LATERAL"
          + " (SELECT e.issuer, e.asset_id, e.representation_id, e.snapshot_id, e.digest_kind,"
          + " e.subject_digest_algorithm, e.subject_digest, e.issued_at, e.valid_from,"
          + " e.valid_until, e.assessment_ended_at, e.statement_count, e.withdrawn_at, p.id, p.kid,"
          + " EXISTS (SELECT 1 FROM report o WHERE o.series = p.series"
          + " AND o.payload_jcs <> p.payload_jcs) AS equivocation"
          + " FROM report_entry e JOIN report p ON p.digest = e.digest"
          + " WHERE e.digest = x.digest COLLATE \"C\" LIMIT 1) r";

  /** The first statements of each report of a page, in record order. */
  static final String REPORT_STATEMENTS =
      "SELECT x.digest, s.definition_id, s.definition_algorithm, s.definition_digest,"
          + " s.parameters FROM unnest(?::text[]) AS x(digest) CROSS JOIN LATERAL"
          + " (SELECT definition_id, definition_algorithm, definition_digest, parameters, position"
          + " FROM report_statement WHERE report_statement.digest = x.digest COLLATE \"C\""
          + " ORDER BY position LIMIT ?) s ORDER BY x.digest, s.position";

  /** Which of the searched statement keys each report of a page has. */
  static final String REPORT_MATCHES =
      "SELECT x.digest, s.statement_key FROM unnest(?::text[]) AS x(digest) CROSS JOIN LATERAL"
          + " (SELECT statement_key FROM report_statement"
          + " WHERE report_statement.digest = x.digest COLLATE \"C\""
          + " AND statement_key = ANY(?::text[]) OFFSET 0) s";

  /** The tombstone of a profile named as filter (PROJ-12). */
  static final String TOMBSTONE =
      "SELECT artifact_type, deleted_at, reason FROM artifact_tombstone WHERE digest = ?";

  /** Whether the catalogue holds a profile under an id and digest. */
  static final String PROFILE_HELD =
      "SELECT EXISTS (SELECT 1 FROM artifact_id i JOIN profile_entry p ON p.digest = i.digest"
          + " WHERE i.id = ? AND i.digest = ?)";

  /** The requirements of a profile in order, with their statement keys. */
  static final String PROFILE_REQUIREMENTS =
      "SELECT requirement_id, statement_key FROM profile_requirement WHERE digest = ?"
          + " ORDER BY position";

  /**
   * The page query of a profile search.
   *
   * @param filter the filter
   * @param cursor the position after which the page starts, or null
   * @param fetch the number of rows to read ({@code limit + 1})
   * @return the query
   */
  static Sql profiles(ProfileFilter filter, @Nullable SearchCursor cursor, int fetch) {
    List<Object> params = new ArrayList<>();
    String definition = filter.definition();
    String definitionDigest = filter.definitionDigest();
    String definitionColumn = definitionDigest != null ? "ref_key" : "definition_key";
    String definitionKey =
        definition == null
            ? null
            : definitionDigest != null
                ? IndexedStatement.refKey(definition, Sha256.ALGORITHM, definitionDigest)
                : IndexedStatement.key(definition);
    String purpose = filter.purpose();
    if (purpose != null || definitionKey == null) {
      List<String> where = new ArrayList<>();
      if (purpose != null) {
        where.add("p.purpose_key = ?");
        params.add(IndexedStatement.key(purpose));
      }
      if (cursor != null) {
        where.add(after("p"));
        afterParams(params, cursor);
      }
      if (!filter.includeWithdrawn()) {
        where.add(NOT_WITHDRAWN.formatted("p"));
      }
      if (definitionKey != null) {
        where.add(
            "EXISTS (SELECT 1 FROM profile_definition d WHERE d.digest = p.digest AND d."
                + definitionColumn
                + " = ?)");
        params.add(definitionKey);
      }
      params.add(fetch);
      return new Sql(
          "SELECT p.digest, p.stored_at FROM profile_entry p"
              + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where))
              + " ORDER BY p.stored_at DESC, p.digest LIMIT ?",
          params);
    }
    List<String> where = new ArrayList<>();
    where.add("d." + definitionColumn + " = ?");
    params.add(definitionKey);
    if (cursor != null) {
      where.add(after("d"));
      afterParams(params, cursor);
    }
    if (!filter.includeWithdrawn()) {
      where.add(NOT_WITHDRAWN.formatted("d"));
    }
    params.add(fetch);
    return new Sql(
        "SELECT DISTINCT d.stored_at, d.digest FROM profile_definition d WHERE "
            + String.join(" AND ", where)
            + " ORDER BY d.stored_at DESC, d.digest LIMIT ?",
        params);
  }

  /** The fields of the profiles of a page. */
  static final String PROFILE_DETAILS =
      "SELECT x.digest, p.id, p.version, p.name, p.purpose_id, p.withdrawn_at"
          + " FROM unnest(?::text[]) AS x(digest)"
          + " CROSS JOIN LATERAL (SELECT id, version, name, purpose_id, withdrawn_at FROM profile_entry"
          + " WHERE profile_entry.digest = x.digest COLLATE \"C\" LIMIT 1) p";

  /** The definitions of the profiles of a page, in requirement order. */
  static final String PROFILE_DEFINITIONS =
      "SELECT x.digest, d.definition_id, d.definition_algorithm, d.definition_digest"
          + " FROM unnest(?::text[]) AS x(digest) CROSS JOIN LATERAL"
          + " (SELECT definition_id, definition_algorithm, definition_digest, position"
          + " FROM profile_definition WHERE profile_definition.digest = x.digest COLLATE \"C\""
          + " OFFSET 0) d"
          + " ORDER BY x.digest, d.position";
}
