package org.openfitnessframework.off.catalogue.issuer;

/** A directory cursor that is malformed or belongs to other filters. */
public final class InvalidIssuerCursorException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public InvalidIssuerCursorException() {
    super("Invalid cursor.");
  }
}
