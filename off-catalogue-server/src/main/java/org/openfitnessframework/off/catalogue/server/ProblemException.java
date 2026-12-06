package org.openfitnessframework.off.catalogue.server;

import java.util.List;

/** Ends a request with a problem response (RFC 9457). */
public final class ProblemException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * One violation of an input rule, passed through from off-core.
   *
   * @param code the violation code
   * @param pointer JSON Pointer to the offending value, {@code ""} for the document
   * @param message English description
   */
  public record Violation(String code, String pointer, String message) {}

  private final ProblemCode code;
  private final String detail;
  private final transient List<Violation> violations;

  /**
   * Creates the exception.
   *
   * @param code the problem code
   * @param detail English explanation for the client; never paths, hosts, tokens or bodies
   */
  public ProblemException(ProblemCode code, String detail) {
    this(code, detail, List.of());
  }

  /**
   * Creates the exception with violations.
   *
   * @param code the problem code
   * @param detail English explanation for the client; never paths, hosts, tokens or bodies
   * @param violations the violations of the input, written as the {@code violations} member
   */
  public ProblemException(ProblemCode code, String detail, List<Violation> violations) {
    super(detail, null, false, false);
    this.code = code;
    this.detail = detail;
    this.violations = List.copyOf(violations);
  }

  /**
   * The violations of the input.
   *
   * @return the violations, empty for most problems
   */
  public List<Violation> violations() {
    return violations;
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
