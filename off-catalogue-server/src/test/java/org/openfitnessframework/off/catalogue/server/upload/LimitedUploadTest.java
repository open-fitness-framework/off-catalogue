package org.openfitnessframework.off.catalogue.server.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** PROJ-16 AC-9 and AC-15: the counting body stream. */
class LimitedUploadTest {

  @Test
  void passesABodyOfExactlyTheLimit() throws IOException {
    LimitedUpload upload = new LimitedUpload(new ByteArrayInputStream(new byte[10]), 10, 10);
    assertThat(upload.readAllBytes()).hasSize(10);
    assertThat(upload.received()).isEqualTo(10);
    assertThat(upload.read()).isEqualTo(-1);
    assertThat(upload.read(new byte[1], 0, 0)).isZero();
  }

  @Test
  void stopsOneBytePastTheLimit() {
    LimitedUpload upload = new LimitedUpload(new ByteArrayInputStream(new byte[100]), 10, -1);
    assertThatThrownBy(upload::readAllBytes).isInstanceOf(UploadTooLargeException.class);
    assertThat(upload.received()).isEqualTo(11);
  }

  @Test
  void aBodyShorterThanItsContentLengthIsAborted() throws IOException {
    LimitedUpload upload = new LimitedUpload(new ByteArrayInputStream(new byte[3]), 10, 5);
    assertThat(upload.read()).isZero();
    assertThatThrownBy(upload::readAllBytes)
        .isInstanceOfSatisfying(
            UploadAbortedException.class, e -> assertThat(e.received()).isEqualTo(3));
  }

  @Test
  void aReadErrorIsAborted() {
    InputStream broken =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("connection reset");
          }

          @Override
          public int read(byte[] buffer, int offset, int length) throws IOException {
            throw new IOException("connection reset");
          }
        };
    LimitedUpload upload = new LimitedUpload(broken, 10, -1);
    assertThatThrownBy(upload::read)
        .isInstanceOf(UploadAbortedException.class)
        .hasMessage("The upload broke off.")
        .hasCauseInstanceOf(IOException.class);
    upload.close();
    assertThatThrownBy(() -> new LimitedUpload(broken, -1, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
