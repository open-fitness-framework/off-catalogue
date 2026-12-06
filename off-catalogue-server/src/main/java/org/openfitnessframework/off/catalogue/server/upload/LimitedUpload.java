package org.openfitnessframework.off.catalogue.server.upload;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * The request body of an upload as a stream. Counts the bytes, stops with {@link
 * UploadTooLargeException} as soon as one byte more than the limit has arrived, and turns every
 * read error of the connection (and a body shorter than its {@code Content-Length}) into an {@link
 * UploadAbortedException}, so that callers can tell a broken upload from a failing temporary file.
 */
public final class LimitedUpload extends InputStream {

  private final InputStream body;
  private final long limit;
  private final long contentLength;
  private long received;

  /**
   * Wraps a request body.
   *
   * @param body the body as read from the connection
   * @param limit the most bytes accepted
   * @param contentLength the announced length, or -1 if none was announced
   */
  public LimitedUpload(InputStream body, long limit, long contentLength) {
    this.body = Objects.requireNonNull(body, "body");
    if (limit < 0) {
      throw new IllegalArgumentException("limit must not be negative");
    }
    this.limit = limit;
    this.contentLength = contentLength;
  }

  /**
   * The bytes received so far.
   *
   * @return a count
   */
  public long received() {
    return received;
  }

  @Override
  public int read() throws IOException {
    byte[] one = new byte[1];
    int n = read(one, 0, 1);
    return n < 0 ? -1 : one[0] & 0xff;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    Objects.checkFromIndexSize(offset, length, buffer.length);
    if (length == 0) {
      return 0;
    }
    // Never ask for more than one byte past the limit
    int wanted = (int) Math.min(length, limit - received + 1);
    int n;
    try {
      n = body.read(buffer, offset, wanted);
    } catch (IOException e) {
      throw new UploadAbortedException(received, e);
    }
    if (n < 0) {
      if (contentLength >= 0 && received < contentLength) {
        throw new UploadAbortedException(received, null);
      }
      return -1;
    }
    received += n;
    if (received > limit) {
      throw new UploadTooLargeException();
    }
    return n;
  }

  /** Does not close the connection's stream: the server answers on it. */
  @Override
  public void close() {
    // nothing to release
  }
}
