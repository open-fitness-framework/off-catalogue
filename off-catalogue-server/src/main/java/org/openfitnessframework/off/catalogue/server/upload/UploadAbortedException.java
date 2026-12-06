package org.openfitnessframework.off.catalogue.server.upload;

import java.io.IOException;
import org.jspecify.annotations.Nullable;

/**
 * Reading the request body failed: the client disconnected, sent fewer bytes than its {@code
 * Content-Length}, or sent nothing for the server's idle time. Never carries body bytes.
 */
public final class UploadAbortedException extends IOException {

  private static final long serialVersionUID = 1L;

  private final long received;

  /**
   * Creates the exception.
   *
   * @param received the number of bytes received before the upload broke off
   * @param cause the read error, or null for a body shorter than its {@code Content-Length}
   */
  public UploadAbortedException(long received, @Nullable Throwable cause) {
    super("The upload broke off.", cause);
    this.received = received;
  }

  /**
   * The bytes received before the upload broke off.
   *
   * @return a count, never the bytes
   */
  public long received() {
    return received;
  }
}
