package org.openfitnessframework.off.catalogue.search;

/** A search cursor that is malformed or was made for other filters. */
public final class InvalidSearchCursorException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception; it carries no details of the cursor. */
  public InvalidSearchCursorException() {
    super("The cursor is malformed or belongs to other filters.");
  }
}
