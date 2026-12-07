package org.openfitnessframework.off.catalogue.store;

import java.util.Objects;

/** The digest was legally deleted; only its tombstone remains (PROJ-12). */
public final class ArtifactDeletedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  @SuppressWarnings("serial") // an immutable record
  private final Tombstone tombstone;

  /**
   * Creates the exception.
   *
   * @param tombstone the tombstone of the digest
   */
  public ArtifactDeletedException(Tombstone tombstone) {
    super("The artifact was deleted for a legal reason.", null, false, false);
    this.tombstone = Objects.requireNonNull(tombstone, "tombstone");
  }

  /**
   * The tombstone.
   *
   * @return deletion time and reason category
   */
  public Tombstone tombstone() {
    return tombstone;
  }
}
