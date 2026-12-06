package org.openfitnessframework.off.catalogue.store;

/**
 * The result of a successful store.
 *
 * @param digest the SHA-256 digest of the received bytes
 * @param outcome what changed
 */
public record StoreResult(Sha256 digest, Outcome outcome) {

  /** What a store changed. */
  public enum Outcome {
    /** A new digest: the bytes were written. */
    STORED,
    /** The digest was already held; the id was added to its ids. */
    ID_ADDED,
    /** The digest was already held, under this id too (or it is evidence): nothing changed. */
    UNCHANGED
  }
}
