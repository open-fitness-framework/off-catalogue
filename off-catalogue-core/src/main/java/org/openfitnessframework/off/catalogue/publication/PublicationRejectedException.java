package org.openfitnessframework.off.catalogue.publication;

import java.util.List;
import java.util.Objects;

/** A profile or definition was refused before it reached the store; nothing was stored. */
public final class PublicationRejectedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Why a document was refused. */
  public enum Reason {
    /** The bytes do not match the expected digest. */
    DIGEST_MISMATCH,
    /** off-core refuses the definition (structure or {@code parameterSchema}). */
    INVALID_DEFINITION,
    /** off-core refuses the profile (structure or requirements against their definitions). */
    INVALID_PROFILE,
    /** A requirement pins a definition the catalogue does not hold with that id + digest. */
    UNRESOLVED_DEFINITION,
    /** A {@code version} longer than 255 characters. */
    VERSION_TOO_LONG,
    /** An {@code id} the catalogue cannot hold: longer than 2048 characters or not RFC 3986. */
    ID_NOT_ACCEPTED,
    /** A requirement of a new profile pins a withdrawn definition (PROJ-12). */
    DEFINITION_WITHDRAWN
  }

  private final Reason reason;

  @SuppressWarnings("serial") // an immutable list of records
  private final List<PublicationViolation> violations;

  /**
   * Creates the exception.
   *
   * @param reason why
   * @param message English explanation without document bytes
   * @param violations the violations, possibly empty
   */
  public PublicationRejectedException(
      Reason reason, String message, List<PublicationViolation> violations) {
    super(message, null, false, false);
    this.reason = Objects.requireNonNull(reason, "reason");
    this.violations = List.copyOf(violations);
  }

  /**
   * Why the document was refused.
   *
   * @return the reason
   */
  public Reason reason() {
    return reason;
  }

  /**
   * The violations, in document order.
   *
   * @return the violations; empty for a digest mismatch
   */
  public List<PublicationViolation> violations() {
    return violations;
  }
}
