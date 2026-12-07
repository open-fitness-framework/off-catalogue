package org.openfitnessframework.off.catalogue.store;

/**
 * The SQL of the artifact store, in one place so that the {@code EXPLAIN} tests run exactly these
 * statements.
 */
final class ArtifactQueries {

  private ArtifactQueries() {}

  static final String INSERT_ARTIFACT =
      "INSERT INTO artifact (digest, artifact_type, media_type, size, stored_at, location, content)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (digest) DO NOTHING";

  static final String INSERT_ID =
      "INSERT INTO artifact_id (id, digest, stored_at) VALUES (?, ?, ?)"
          + " ON CONFLICT (id, digest) DO NOTHING";

  static final String INSERT_HELD_ID =
      "INSERT INTO held_id (id, artifact_type, owner_sub, created_at) VALUES (?, ?, ?, ?)"
          + " ON CONFLICT (id) DO NOTHING";

  /** Type and owner of an id, by id. */
  static final String HELD_ID = "SELECT artifact_type, owner_sub FROM held_id WHERE id = ?";

  /** Type and owner of an id, by id, locked against reassignment until the store commits. */
  static final String HELD_ID_FOR_SHARE = HELD_ID + " FOR SHARE";

  static final String INSERT_PROVENANCE =
      "INSERT INTO artifact_provenance (digest, publisher_sub, publisher_label, recorded_at)"
          + " VALUES (?, ?, ?, ?) ON CONFLICT (digest) DO NOTHING";

  static final String INSERT_ID_PROVENANCE =
      "INSERT INTO artifact_id_provenance (id, digest, publisher_sub, publisher_label,"
          + " recorded_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT (id, digest) DO NOTHING";

  /** The label recorded with the first store of a digest, by digest. */
  static final String LABEL_OF_DIGEST =
      "SELECT publisher_label FROM artifact_provenance WHERE digest = ?";

  /** By digest. */
  static final String FIND_BY_DIGEST =
      "SELECT digest, artifact_type, media_type, size, stored_at FROM artifact WHERE digest = ?";

  /** The bytes of a database artifact, by digest. */
  static final String CONTENT_BY_DIGEST = "SELECT content FROM artifact WHERE digest = ?";

  /** By id + digest. */
  static final String HELD_UNDER = "SELECT 1 FROM artifact_id WHERE id = ? AND digest = ?";

  /** The sorted ids of a digest. */
  static final String IDS_OF_DIGEST =
      "SELECT id FROM artifact_id WHERE digest = ? ORDER BY id LIMIT ?";

  private static final String VERSIONS_SELECT =
      "SELECT i.digest, a.artifact_type, a.media_type, a.size, i.stored_at, p.publisher_label,"
          + " v.version, w.withdrawn_at"
          + " FROM artifact_id i JOIN artifact a ON a.digest = i.digest"
          + " LEFT JOIN artifact_id_provenance p ON p.id = i.id AND p.digest = i.digest"
          + " LEFT JOIN published_version v ON v.digest = i.digest AND v.id = i.id"
          + " LEFT JOIN artifact_withdrawal w ON w.digest = i.digest"
          + " WHERE i.id = ?";

  private static final String VERSIONS_ORDER = " ORDER BY i.stored_at, i.digest LIMIT ?";

  /** By id, first page. */
  static final String VERSIONS_FIRST = VERSIONS_SELECT + VERSIONS_ORDER;

  /** By id with a cursor. */
  static final String VERSIONS_AFTER =
      VERSIONS_SELECT + " AND (i.stored_at, i.digest) > (?, ?)" + VERSIONS_ORDER;

  static final String INSERT_VERSION =
      "INSERT INTO published_version (digest, id, version, artifact_type, name, kind, purpose_id)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING";

  /** The digest that an id + version names. */
  static final String DIGEST_OF_VERSION =
      "SELECT digest FROM published_version WHERE id = ? AND version = ?";

  /** The document summary of a digest. */
  static final String SUMMARY_OF_DIGEST =
      "SELECT artifact_type, id, version, name, kind, purpose_id FROM published_version"
          + " WHERE digest = ?";

  /** The bytes of a definition held under exactly this id + digest. */
  static final String DEFINITION_CONTENT =
      "SELECT a.content FROM artifact_id i JOIN artifact a ON a.digest = i.digest"
          + " WHERE i.id = ? AND i.digest = ? AND a.artifact_type = 'definition'";

  // --- PROJ-12: withdrawal and legal deletion ---

  /**
   * Serialises the store, withdrawal and deletion of one digest until the transaction ends: the
   * first key is fixed, the second the first 32 bits of the digest. The two-key form never collides
   * with the one-key locks of PROJ-7.
   */
  static final String LOCK_DIGEST = "SELECT 1 FROM pg_advisory_xact_lock(1330, ?)";

  /** The tombstone of a digest. */
  static final String TOMBSTONE =
      "SELECT digest, artifact_type, deleted_at, reason FROM artifact_tombstone WHERE digest = ?";

  /** When a digest was withdrawn. */
  static final String WITHDRAWN_AT =
      "SELECT withdrawn_at FROM artifact_withdrawal WHERE digest = ?";

  /**
   * The second key of {@link #LOCK_DIGEST}.
   *
   * @param digest the digest
   * @return its first 32 bits
   */
  static int lockKey(Sha256 digest) {
    return (int) Long.parseLong(digest.hex().substring(0, 8), 16);
  }
}
