package org.openfitnessframework.off.catalogue.store;

import org.jspecify.annotations.Nullable;

/**
 * The blob store cannot be used: unreachable, too slow, wrong credentials, missing bucket or an I/O
 * error. The message names the cause and never contains a credential.
 */
public final class BlobStoreUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final boolean configurationProblem;

  /**
   * Creates the exception.
   *
   * @param cause safe description of the cause, e.g. {@code S3 error AccessDenied (HTTP 403)}
   * @param configurationProblem true for causes an operator has to fix (credentials, bucket)
   * @param exception the underlying exception, or null
   */
  public BlobStoreUnavailableException(
      String cause, boolean configurationProblem, @Nullable Throwable exception) {
    super(cause, exception);
    this.configurationProblem = configurationProblem;
  }

  /**
   * Whether the cause is a configuration problem (logged at error level) rather than a transient
   * one.
   *
   * @return true for wrong credentials or a missing bucket
   */
  public boolean configurationProblem() {
    return configurationProblem;
  }
}
