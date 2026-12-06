package org.openfitnessframework.off.catalogue.fetch;

/**
 * A fetch failed or was refused by the network controls. A <em>temporary</em> failure (time limit,
 * connection, DNS, TLS handshake, truncated response, {@code 5xx}, {@code 429}, {@code 408}) may
 * succeed when tried again later; every other failure is permanent: the URL, its answer or a
 * network control refuses it.
 */
public final class FetchException extends Exception {

  private static final long serialVersionUID = 1L;

  private final boolean temporary;

  /**
   * Creates a permanent failure.
   *
   * @param cause short English cause, safe to log: never a query string, token or body
   */
  public FetchException(String cause) {
    this(cause, false);
  }

  /**
   * Creates the exception.
   *
   * @param cause short English cause, safe to log: never a query string, token or body
   * @param temporary whether trying again later may succeed
   */
  public FetchException(String cause, boolean temporary) {
    super(cause, null, false, false);
    this.temporary = temporary;
  }

  /**
   * Creates a temporary failure.
   *
   * @param cause short English cause, safe to log
   * @return the exception
   */
  static FetchException temporary(String cause) {
    return new FetchException(cause, true);
  }

  /**
   * Whether trying again later may succeed.
   *
   * @return true for time limits, connection failures and server-side statuses
   */
  public boolean isTemporary() {
    return temporary;
  }
}
