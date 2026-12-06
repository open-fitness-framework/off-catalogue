package org.openfitnessframework.off.catalogue.server;

/** Ends a request with a problem response (RFC 9457). */
public final class ProblemException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ProblemCode code;
  private final String detail;

  /**
   * Creates the exception.
   *
   * @param code the problem code
   * @param detail English explanation for the client; never paths, hosts, tokens or bodies
   */
  public ProblemException(ProblemCode code, String detail) {
    super(detail, null, false, false);
    this.code = code;
    this.detail = detail;
  }

  /**
   * The explanation for the client.
   *
   * @return the detail
   */
  public String detail() {
    return detail;
  }

  /**
   * The problem code.
   *
   * @return the code
   */
  public ProblemCode code() {
    return code;
  }
}
