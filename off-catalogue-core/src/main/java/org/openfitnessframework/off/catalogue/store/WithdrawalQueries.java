package org.openfitnessframework.off.catalogue.store;

/**
 * The SQL of withdrawal and legal deletion (PROJ-12), in one place so that the {@code EXPLAIN}
 * tests run exactly these statements.
 */
final class WithdrawalQueries {

  private WithdrawalQueries() {}

  static final String INSERT_WITHDRAWAL =
      "INSERT INTO artifact_withdrawal (digest, withdrawn_at) VALUES (?, ?)"
          + " ON CONFLICT (digest) DO NOTHING";

  static final String DELETE_WITHDRAWAL = "DELETE FROM artifact_withdrawal WHERE digest = ?";

  /** The sub of the first publisher of a digest. */
  static final String FIRST_PUBLISHER =
      "SELECT publisher_sub FROM artifact_provenance WHERE digest = ?";

  /** Whether the digest is held under at least one id and the sub owns every one of them. */
  static final String OWNS_EVERY_ID =
      "SELECT count(*) > 0 AND count(*) = count(*) FILTER (WHERE h.owner_sub = ?)"
          + " FROM artifact_id i JOIN held_id h ON h.id = i.id WHERE i.digest = ?";

  /** The withdrawal mark on the search rows of a report: time (or null), digest. */
  static final String[] MARK_REPORT = {
    "UPDATE report_entry SET withdrawn_at = ? WHERE digest = ?",
    "UPDATE report_statement SET withdrawn_at = ? WHERE digest = ?"
  };

  /** The withdrawal mark on the search rows of a profile: time (or null), digest. */
  static final String[] MARK_PROFILE = {
    "UPDATE profile_entry SET withdrawn_at = ? WHERE digest = ?",
    "UPDATE profile_definition SET withdrawn_at = ? WHERE digest = ?"
  };

  /** The withdrawal mark on the published version of a definition (PROJ-15): time, digest. */
  static final String[] MARK_DEFINITION = {
    "UPDATE published_version SET withdrawn_at = ? WHERE digest = ?"
  };

  /** Which of the given definition digests are withdrawn. */
  static final String WITHDRAWN_OF =
      "SELECT digest FROM artifact_withdrawal WHERE digest = ANY(?::text[])";

  // --- legal deletion ---

  static final String INSERT_TOMBSTONE =
      "INSERT INTO artifact_tombstone (digest, artifact_type, deleted_at, reason)"
          + " VALUES (?, ?, ?, ?) ON CONFLICT (digest) DO NOTHING";

  static final String DELETE_TOMBSTONE = "DELETE FROM artifact_tombstone WHERE digest = ?";

  /** The lock of PROJ-7's ingest of one issuer + id (first 64 bits of the series key). */
  static final String LOCK_SERIES = "SELECT 1 FROM pg_advisory_xact_lock(?)";

  /** The report row of a digest, for the issuer directory. */
  static final String REPORT_ROW = "SELECT issuer, kid, series FROM report WHERE digest = ?";

  /** The rows that refer to a digest, in foreign key order; each takes the digest. */
  static final String[] ERASE_DIGEST = {
    "DELETE FROM report_statement WHERE digest = ?",
    "DELETE FROM report_entry WHERE digest = ?",
    "DELETE FROM report WHERE digest = ?",
    "DELETE FROM profile_requirement WHERE digest = ?",
    "DELETE FROM profile_definition WHERE digest = ?",
    "DELETE FROM profile_entry WHERE digest = ?",
    "DELETE FROM published_version WHERE digest = ?"
  };

  /** Every id of a digest (not limited: each is erased). */
  static final String ALL_IDS_OF_DIGEST = "SELECT id FROM artifact_id WHERE digest = ? ORDER BY id";

  static final String DELETE_ID_PROVENANCE =
      "DELETE FROM artifact_id_provenance WHERE id = ? AND digest = ?";

  static final String DELETE_ID = "DELETE FROM artifact_id WHERE id = ? AND digest = ?";

  /** A report id without any digest left; owned ids stay (id, id). */
  static final String DELETE_EMPTY_REPORT_ID =
      "DELETE FROM held_id WHERE id = ? AND artifact_type = 'report'"
          + " AND NOT EXISTS (SELECT 1 FROM artifact_id WHERE artifact_id.id = ?)";

  /** The last rows of the digest itself, in foreign key order. */
  static final String[] ERASE_ARTIFACT = {
    "DELETE FROM artifact_provenance WHERE digest = ?",
    "DELETE FROM artifact_withdrawal WHERE digest = ?",
    "DELETE FROM artifact WHERE digest = ?"
  };
}
