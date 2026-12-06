package org.openfitnessframework.off.catalogue.server.upload;

import java.io.IOException;

/** The request body passed the size limit of its artifact type; the upload stops at once. */
public final class UploadTooLargeException extends IOException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception. */
  public UploadTooLargeException() {
    super("The upload is larger than the size limit of its artifact type.");
  }
}
