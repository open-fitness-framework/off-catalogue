package org.openfitnessframework.off.catalogue.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
  private final int status;
  private final transient Map<String, String> members;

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
    this(code, detail, violations, code.status(), Map.of());
  }

  /**
   * Creates the exception with a status of its own and extra members (PROJ-12: {@code
   * ARTIFACT_DELETED} is {@code 410} on reads and {@code 409} on writes, with {@code deletedAt} and
   * {@code reason}).
   *
   * @param code the problem code
   * @param detail English explanation for the client; never paths, hosts, tokens or bodies
   * @param status the HTTP status
   * @param members extra string members of the problem, in order
   */
  public ProblemException(
      ProblemCode code, String detail, int status, Map<String, String> members) {
    this(code, detail, List.of(), status, members);
  }

  private ProblemException(
      ProblemCode code,
      String detail,
      List<Violation> violations,
      int status,
      Map<String, String> members) {
    super(detail, null, false, false);
    this.code = code;
    this.detail = detail;
    this.violations = List.copyOf(violations);
    this.status = status;
    this.members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
  }

  /**
   * The HTTP status.
   *
   * @return the code's status unless the problem has one of its own
   */
  public int status() {
    return status;
  }

  /**
   * Extra string members of the problem.
   *
   * @return the members, in order; empty for most problems
   */
  public Map<String, String> members() {
    return members;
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
