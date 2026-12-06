package org.openfitnessframework.off.catalogue.server.gateway;

/** No copy of the gateway JWKS younger than its max age: tokens cannot be checked now. */
public final class JwksUnavailableException extends Exception {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public JwksUnavailableException() {
    super("gateway JWKS unavailable", null, false, false);
  }
}
