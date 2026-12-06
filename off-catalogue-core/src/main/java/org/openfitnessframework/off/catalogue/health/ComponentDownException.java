package org.openfitnessframework.off.catalogue.health;

/**
 * A component is down. The message is shown in {@code /health} and logged: it names the cause
 * without host names, credentials or exception messages.
 */
public final class ComponentDownException extends Exception {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param error safe description, e.g. {@code S3 error AccessDenied (HTTP 403)}
   */
  public ComponentDownException(String error) {
    super(error);
  }

  /**
   * The safe description of the cause.
   *
   * @return the error text
   */
  public String error() {
    String message = getMessage();
    return message == null ? "down" : message;
  }
}
