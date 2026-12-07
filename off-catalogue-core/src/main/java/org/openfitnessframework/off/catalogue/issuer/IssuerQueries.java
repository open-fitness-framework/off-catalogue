package org.openfitnessframework.off.catalogue.issuer;

/**
 * The SQL of the issuer directory, in one place so that the {@code EXPLAIN} tests run exactly these
 * statements.
 */
final class IssuerQueries {

  private IssuerQueries() {}

  private static final String SELECT_ENTRY =
      "SELECT issuer, first_report_at, last_report_at, report_count FROM issuer_entry";

  private static final String ORDER = " ORDER BY issuer LIMIT ?";

  /** All issuers, first page. */
  static final String PAGE_FIRST = SELECT_ENTRY + ORDER;

  /** All issuers after a cursor; also a prefix without upper bound after a cursor. */
  static final String PAGE_AFTER = SELECT_ENTRY + " WHERE issuer > ?" + ORDER;

  /** A prefix range, first page: from the prefix to its upper bound. */
  static final String RANGE_FIRST = SELECT_ENTRY + " WHERE issuer >= ? AND issuer < ?" + ORDER;

  /** A prefix range after a cursor. */
  static final String RANGE_AFTER = SELECT_ENTRY + " WHERE issuer > ? AND issuer < ?" + ORDER;

  /** A prefix without upper bound (only U+10FFFF characters), first page. */
  static final String FROM_FIRST = SELECT_ENTRY + " WHERE issuer >= ?" + ORDER;

  /** Exactly one issuer. */
  static final String EXACT = SELECT_ENTRY + " WHERE issuer = ?" + ORDER;

  /** Exactly one issuer after a cursor. */
  static final String EXACT_AFTER = SELECT_ENTRY + " WHERE issuer = ? AND issuer > ?" + ORDER;

  /** The most recently used keys of each issuer of a page. */
  static final String KIDS_OF =
      "SELECT e.issuer, k.kid, k.first_report_at, k.last_report_at"
          + " FROM unnest(?::text[]) AS e(issuer) CROSS JOIN LATERAL"
          + " (SELECT kid, first_report_at, last_report_at FROM issuer_kid"
          + " WHERE issuer_kid.issuer = e.issuer COLLATE \"C\""
          + " ORDER BY last_report_at DESC, kid LIMIT ?) k"
          + " ORDER BY k.last_report_at DESC, k.kid";

  /** Whether the series (issuer + id) holds no other digest: the id is new for the issuer. */
  static final String ID_IS_NEW =
      "SELECT NOT EXISTS (SELECT 1 FROM report WHERE series = ? AND digest <> ?)";

  /**
   * Lists the issuer (its first report: count 1) or updates its entry with one more report digest
   * (count + the last parameter: 1 for a new id, 0 otherwise).
   */
  static final String UPSERT_ENTRY =
      "INSERT INTO issuer_entry (issuer, first_report_at, last_report_at, report_count)"
          + " VALUES (?, ?, ?, 1) ON CONFLICT (issuer) DO UPDATE SET"
          + " first_report_at = LEAST(issuer_entry.first_report_at, EXCLUDED.first_report_at),"
          + " last_report_at = GREATEST(issuer_entry.last_report_at, EXCLUDED.last_report_at),"
          + " report_count = issuer_entry.report_count + ?";

  /** Records the key use or updates it with one more report digest. */
  static final String UPSERT_KID =
      "INSERT INTO issuer_kid (issuer, kid_key, kid, first_report_at, last_report_at)"
          + " VALUES (?, ?, ?, ?, ?) ON CONFLICT (issuer, kid_key) DO UPDATE SET"
          + " first_report_at = LEAST(issuer_kid.first_report_at, EXCLUDED.first_report_at),"
          + " last_report_at = GREATEST(issuer_kid.last_report_at, EXCLUDED.last_report_at)";

  // --- PROJ-12: an issuer recalculated after one of its report rows was erased ---

  /** Whether the series (issuer + id) holds no report any more. */
  static final String SERIES_IS_EMPTY = "SELECT NOT EXISTS (SELECT 1 FROM report WHERE series = ?)";

  /** First and last storage time of the remaining reports of an issuer. */
  static final String ISSUER_TIMES =
      "SELECT min(ingested_at) AS first_at, max(ingested_at) AS last_at FROM report"
          + " WHERE issuer = ?";

  /** First and last storage time of the remaining reports of an issuer with one key. */
  static final String KID_TIMES =
      "SELECT min(ingested_at) AS first_at, max(ingested_at) AS last_at FROM report"
          + " WHERE issuer = ? AND md5(kid) = md5(?) AND kid = ?";

  static final String UPDATE_ENTRY =
      "UPDATE issuer_entry SET first_report_at = ?, last_report_at = ?,"
          + " report_count = report_count - ? WHERE issuer = ?";

  static final String DELETE_ENTRY = "DELETE FROM issuer_entry WHERE issuer = ?";

  static final String UPDATE_KID =
      "UPDATE issuer_kid SET first_report_at = ?, last_report_at = ?"
          + " WHERE issuer = ? AND kid_key = ?";

  static final String DELETE_KID = "DELETE FROM issuer_kid WHERE issuer = ? AND kid_key = ?";

  static final String DELETE_KIDS = "DELETE FROM issuer_kid WHERE issuer = ?";
}
