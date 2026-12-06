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
      "SELECT i.digest, a.artifact_type, a.media_type, a.size, i.stored_at"
          + " FROM artifact_id i JOIN artifact a ON a.digest = i.digest"
          + " WHERE i.id = ?";

  private static final String VERSIONS_ORDER = " ORDER BY i.stored_at, i.digest LIMIT ?";

  /** By id, first page. */
  static final String VERSIONS_FIRST = VERSIONS_SELECT + VERSIONS_ORDER;

  /** By id with a cursor. */
  static final String VERSIONS_AFTER =
      VERSIONS_SELECT + " AND (i.stored_at, i.digest) > (?, ?)" + VERSIONS_ORDER;
}
