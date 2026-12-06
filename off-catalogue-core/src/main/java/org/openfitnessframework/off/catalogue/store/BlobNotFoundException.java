package org.openfitnessframework.off.catalogue.store;

/** The blob store answered, but holds no object under the key. */
public final class BlobNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param digest the missing key
   */
  public BlobNotFoundException(Sha256 digest) {
    super("No object " + digest.blobKey() + " in the blob store.");
  }
}
