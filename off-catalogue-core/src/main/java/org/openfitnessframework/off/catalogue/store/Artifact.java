package org.openfitnessframework.off.catalogue.store;

import java.time.Instant;

/**
 * Metadata of a stored artifact, fixed by its first store.
 *
 * @param digest SHA-256 of the bytes
 * @param type the artifact type
 * @param mediaType the media type the bytes are served with
 * @param size number of bytes
 * @param storedAt time of the first store (UTC, microseconds)
 */
public record Artifact(
    Sha256 digest, ArtifactType type, String mediaType, long size, Instant storedAt) {

  /**
   * Whether the bytes are in the blob store rather than PostgreSQL.
   *
   * @return true for every type except report, profile and definition
   */
  public boolean inBlobStore() {
    return !type.inDatabase();
  }
}
