package org.openfitnessframework.off.catalogue.store;

/** A versions cursor that is malformed or belongs to another id. */
public final class InvalidCursorException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public InvalidCursorException() {
    super("Invalid cursor.");
  }
}
