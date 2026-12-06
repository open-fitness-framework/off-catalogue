package org.openfitnessframework.off.catalogue.jwks;

/** A JWKS was refused as a whole. */
public final class InvalidJwksException extends Exception {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param cause short English cause, safe to log; never key material
   */
  public InvalidJwksException(String cause) {
    super(cause, null, false, false);
  }
}
