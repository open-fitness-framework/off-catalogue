package org.openfitnessframework.off.catalogue.fetch;

/** A fetch failed or was refused by the network controls. */
public final class FetchException extends Exception {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param cause short English cause, safe to log: never a query string, token or body
   */
  public FetchException(String cause) {
    super(cause, null, false, false);
  }
}
