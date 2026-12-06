package org.openfitnessframework.off.catalogue.ingest;

import java.util.List;
import org.openfitnessframework.off.core.Violation;

/** A report was refused before anything was stored. */
public final class ReportRefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Why a report was refused. */
  public enum Reason {
    /** off-core's {@code ReportVerifier} refused the JWS or the credential. */
    VIOLATIONS,
    /** The issuer publishes no usable JWKS at its issuer URI (permanent). */
    ISSUER_JWKS_UNUSABLE,
    /** The issuer's JWKS could not be fetched right now (temporary). */
    ISSUER_JWKS_UNAVAILABLE,
    /** The credential {@code id} is longer than 2048 characters or not a storable artifact id. */
    ID_NOT_ACCEPTED
  }

  private final Reason reason;
  private final transient List<Violation> violations;

  /**
   * Creates the exception.
   *
   * @param reason why
   * @param message English explanation, safe to show: never the JWS, the payload or a key
   * @param violations off-core's violations for {@link Reason#VIOLATIONS}, otherwise empty
   */
  public ReportRefusedException(Reason reason, String message, List<Violation> violations) {
    super(message, null, false, false);
    this.reason = reason;
    this.violations = List.copyOf(violations);
  }

  /**
   * Why the report was refused.
   *
   * @return the reason
   */
  public Reason reason() {
    return reason;
  }

  /**
   * off-core's violations, unchanged.
   *
   * @return the violations; empty unless the reason is {@link Reason#VIOLATIONS}
   */
  public List<Violation> violations() {
    return violations;
  }
}
