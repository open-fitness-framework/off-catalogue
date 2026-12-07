package org.openfitnessframework.off.catalogue.store;

import java.time.Instant;

/**
 * All that remains of a legally deleted digest (PROJ-12): never an id, a publisher or a note.
 *
 * @param digest the deleted digest
 * @param type the artifact type it had
 * @param deletedAt the time of the (first) deletion, UTC, microseconds
 * @param reason the reason category
 */
public record Tombstone(
    Sha256 digest, ArtifactType type, Instant deletedAt, DeletionReason reason) {}
