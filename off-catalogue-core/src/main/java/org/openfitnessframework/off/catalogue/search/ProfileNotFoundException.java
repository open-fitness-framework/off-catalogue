package org.openfitnessframework.off.catalogue.search;

/** The catalogue holds no profile under the given id and digest. */
public final class ProfileNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public ProfileNotFoundException() {
    super("The catalogue holds no profile with this id and digest.");
  }
}
