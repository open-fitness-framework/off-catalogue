package org.openfitnessframework.off.catalogue.store;

import org.jspecify.annotations.Nullable;

/** The store refused an artifact; nothing was stored. */
public final class StoreRejectedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Why an artifact was refused. */
  public enum Reason {
    /** The artifact type is not one of the nine. */
    UNKNOWN_ARTIFACT_TYPE,
    /** The media type is not syntactically a media type. */
    INVALID_MEDIA_TYPE,
    /** The expected digest is not 64 lowercase hexadecimal characters. */
    INVALID_EXPECTED_DIGEST,
    /** The expected digest differs from the computed one. */
    DIGEST_MISMATCH,
    /** A report, profile or definition larger than 1 MiB. */
    TOO_LARGE,
    /** An artifact other than evidence without an id. */
    ID_REQUIRED,
    /** An id that is not an absolute URI of at most 2048 characters. */
    INVALID_ID,
    /** Evidence with an id: evidence is held by digest only. */
    ID_NOT_ALLOWED,
    /** The digest is already held with another artifact type or media type. */
    CONFLICTING_TYPE,
    /** The id is held with another artifact type: every digest under one id has the same type. */
    CONFLICTING_ID_TYPE,
    /** The id belongs to another publisher. */
    ID_OWNED_BY_ANOTHER_PUBLISHER,
    /** The id was held before ownership existed and has no owner; only an operator assigns one. */
    ID_WITHOUT_OWNER,
    /** The id + version of a profile or definition already names another digest. */
    VERSION_TAKEN,
    /** A document summary that does not fit the request (type or id differ). */
    INVALID_DOCUMENT,
    /** The digest was legally deleted (PROJ-12); its tombstone refuses the bytes. */
    ARTIFACT_DELETED
  }

  private final Reason reason;

  @SuppressWarnings("serial") // an immutable record
  private final @Nullable Tombstone tombstone;

  /**
   * Creates the exception.
   *
   * @param reason why
   * @param message English explanation without artifact bytes
   */
  public StoreRejectedException(Reason reason, String message) {
    super(message);
    this.reason = reason;
    this.tombstone = null;
  }

  /**
   * Refuses the bytes of a legally deleted digest ({@link Reason#ARTIFACT_DELETED}).
   *
   * @param tombstone the tombstone of the digest
   */
  public StoreRejectedException(Tombstone tombstone) {
    super("The digest was deleted for a legal reason; its bytes are not stored again.");
    this.reason = Reason.ARTIFACT_DELETED;
    this.tombstone = tombstone;
  }

  /**
   * The tombstone, for {@link Reason#ARTIFACT_DELETED}.
   *
   * @return the tombstone, or null for every other reason
   */
  public @Nullable Tombstone tombstone() {
    return tombstone;
  }

  /**
   * Why the artifact was refused.
   *
   * @return the reason
   */
  public Reason reason() {
    return reason;
  }
}
