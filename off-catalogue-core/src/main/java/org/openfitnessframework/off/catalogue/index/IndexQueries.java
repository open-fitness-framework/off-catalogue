package org.openfitnessframework.off.catalogue.index;

/**
 * The SQL that writes the search indexes and finds documents without index rows, in one place so
 * that the {@code EXPLAIN} tests run exactly these statements.
 */
public final class IndexQueries {

  private IndexQueries() {}

  static final String INSERT_REPORT_ENTRY =
      "INSERT INTO report_entry (digest, stored_at, issuer, asset_id, asset_key,"
          + " representation_id, representation_key, snapshot_id, snapshot_key, digest_kind,"
          + " subject_digest_algorithm, subject_digest, issued_at, valid_from, valid_until,"
          + " assessment_ended_at, statement_count)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
          + " ON CONFLICT (digest) DO NOTHING";

  static final String INSERT_REPORT_STATEMENT =
      "INSERT INTO report_statement (digest, statement_key, ref_key, definition_key,"
          + " parameters_key, stored_at, position, definition_id, definition_algorithm,"
          + " definition_digest, parameters)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
          + " ON CONFLICT (digest, statement_key) DO NOTHING";

  static final String INSERT_PROFILE_ENTRY =
      "INSERT INTO profile_entry (digest, stored_at, id, version, name, purpose_id, purpose_key)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (digest) DO NOTHING";

  static final String INSERT_PROFILE_REQUIREMENT =
      "INSERT INTO profile_requirement (digest, position, requirement_id, statement_key)"
          + " VALUES (?, ?, ?, ?) ON CONFLICT (digest, position) DO NOTHING";

  static final String INSERT_PROFILE_DEFINITION =
      "INSERT INTO profile_definition (digest, ref_key, definition_key, stored_at, position,"
          + " definition_id, definition_algorithm, definition_digest)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (digest, ref_key) DO NOTHING";

  /** The storage time of a digest. */
  static final String STORED_AT = "SELECT stored_at FROM artifact WHERE digest = ?";

  /**
   * The next reports after a digest, in key order, each with its bytes if it has no index row yet
   * (null otherwise): the backfill walks the report key once instead of comparing whole tables.
   */
  public static final String NEXT_REPORTS =
      "SELECT r.digest, r.ingested_at, (SELECT a.content FROM artifact a WHERE a.digest = r.digest"
          + " AND NOT EXISTS (SELECT 1 FROM report_entry e WHERE e.digest = r.digest)) AS content"
          + " FROM report r WHERE r.digest > ? ORDER BY r.digest LIMIT ?";

  /**
   * The next published versions after a digest, in key order, each with its bytes if it is a
   * profile without index rows (null otherwise).
   */
  public static final String NEXT_PROFILES =
      "SELECT v.digest, (SELECT a.content FROM artifact a WHERE a.digest = v.digest"
          + " AND v.artifact_type = 'profile'"
          + " AND NOT EXISTS (SELECT 1 FROM profile_entry e WHERE e.digest = v.digest)) AS content"
          + " FROM published_version v WHERE v.digest > ? ORDER BY v.digest LIMIT ?";
}
