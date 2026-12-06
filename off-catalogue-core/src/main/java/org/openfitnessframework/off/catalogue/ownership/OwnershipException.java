package org.openfitnessframework.off.catalogue.ownership;

/** An operator operation was refused; nothing was changed. */
public final class OwnershipException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message English explanation for the operator; never contains a {@code sub}
   */
  public OwnershipException(String message) {
    super(message, null, false, false);
  }
}
