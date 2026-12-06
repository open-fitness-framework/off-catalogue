package org.openfitnessframework.off.catalogue.server.gateway;

/** A token failed one check; the check's name is logged, never the token. */
public final class TokenRejectedException extends Exception {

  private static final long serialVersionUID = 1L;

  private final String check;

  /**
   * Creates the exception.
   *
   * @param check short name of the failed check, e.g. {@code aud}
   */
  public TokenRejectedException(String check) {
    super(check, null, false, false);
    this.check = check;
  }

  /**
   * The failed check.
   *
   * @return e.g. {@code exp}
   */
  public String check() {
    return check;
  }
}
