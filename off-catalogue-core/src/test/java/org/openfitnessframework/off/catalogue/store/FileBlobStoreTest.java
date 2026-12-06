package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileBlobStoreTest extends BlobStoreContract {

  @TempDir Path root;

  private FileBlobStore store;

  @BeforeEach
  void createStore() {
    store = new FileBlobStore(root);
  }

  @Override
  protected BlobStore store() {
    return store;
  }

  @Test
  void keepsObjectsUnderTheirDigest() throws IOException {
    Path file = randomFile(100);
    Sha256 digest = Sha256.of(Files.readAllBytes(file));
    store.put(digest, file, 100);

    assertThat(root.resolve("sha256").resolve(digest.hex())).hasSameBinaryContentAs(file);
    assertThat(store.kind()).isEqualTo("file");
  }

  @Test
  void anInterruptedWriteLeavesNoFileUnderTheFinalName() throws IOException {
    Sha256 digest = Sha256.of(new byte[] {1, 2, 3});
    InputStream failing =
        new InputStream() {
          private int left = 100_000;

          @Override
          public int read() throws IOException {
            if (left-- == 0) {
              throw new IOException("connection reset");
            }
            return 7;
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
              throw new IOException("connection reset");
            }
            int n = Math.min(len, left);
            java.util.Arrays.fill(b, off, off + n, (byte) 7);
            left -= n;
            return n;
          }
        };

    assertThatThrownBy(() -> store.write(digest, failing)).isInstanceOf(IOException.class);

    assertThat(root.resolve("sha256").resolve(digest.hex())).doesNotExist();
    try (Stream<Path> staged = Files.list(root.resolve("tmp"))) {
      assertThat(staged).isEmpty();
    }
  }

  @Test
  void anUnreadableSourceIsReportedAsUnavailable() {
    Sha256 digest = Sha256.of(new byte[] {9});
    assertThatThrownBy(() -> store.put(digest, files.resolve("missing"), 1))
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessage("File blob store I/O error");
  }

  @Test
  void aRemovedDirectoryIsReportedAsUnavailable() throws IOException {
    Files.delete(root.resolve("sha256"));
    assertThatThrownBy(() -> store.exists(Sha256.of(new byte[0])))
        .isInstanceOf(BlobStoreUnavailableException.class)
        .matches(e -> ((BlobStoreUnavailableException) e).configurationProblem());
  }

  @Test
  void aBlockedDirectoryCannotBeCreated() throws IOException {
    Path file = root.resolve("plain-file");
    Files.writeString(file, "x");
    assertThatThrownBy(() -> new FileBlobStore(file))
        .isInstanceOf(java.io.UncheckedIOException.class);
  }

  @Test
  void anUnreadableObjectIsReportedAsUnavailable() throws IOException {
    Sha256 digest = Sha256.of(new byte[] {4});
    // A directory where the object should be: exists, but cannot be opened as a file
    Files.createDirectories(root.resolve("sha256").resolve(digest.hex()));
    assertThatThrownBy(() -> store.open(digest).read())
        .isInstanceOfAny(BlobStoreUnavailableException.class, IOException.class);
  }

  @Test
  void accessCheckLeavesNoProbeFile() throws IOException {
    store.checkAccess();

    try (Stream<Path> staged = Files.list(root.resolve("tmp"));
        Stream<Path> objects = Files.list(root.resolve("sha256"))) {
      assertThat(staged).isEmpty();
      assertThat(objects).isEmpty();
    }
  }

  @Test
  void accessCheckFailsWithoutTheDirectory() throws IOException {
    Files.delete(root.resolve("tmp"));

    assertThatThrownBy(store::checkAccess)
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessage("File blob store directory missing");
  }

  @Test
  void accessCheckFailsWhenTheDirectoryIsNotWritable() throws IOException {
    Path staging = root.resolve("tmp");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        staging.toFile().setWritable(false, false), "cannot make the directory read-only");
    try {
      org.junit.jupiter.api.Assumptions.assumeFalse(
          Files.isWritable(staging), "running with permissions that ignore the mode");
      assertThatThrownBy(store::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessage("File blob store directory not writable");
    } finally {
      staging.toFile().setWritable(true, false);
    }
  }

  @Test
  void accessCheckFailsWhenTheObjectDirectoryIsNotReadable() throws IOException {
    Path objects = root.resolve("sha256");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        objects.toFile().setReadable(false, false), "cannot make the directory unreadable");
    try {
      org.junit.jupiter.api.Assumptions.assumeFalse(
          Files.isReadable(objects), "running with permissions that ignore the mode");
      assertThatThrownBy(store::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessage("File blob store directory not readable");
    } finally {
      objects.toFile().setReadable(true, false);
    }
  }

  @Test
  void accessCheckFailsWhenTheObjectDirectoryIsNotWritable() throws IOException {
    Path objects = root.resolve("sha256");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        objects.toFile().setWritable(false, false), "cannot make the directory read-only");
    try {
      org.junit.jupiter.api.Assumptions.assumeFalse(
          Files.isWritable(objects), "running with permissions that ignore the mode");
      assertThatThrownBy(store::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessage("File blob store object directory not writable");
      // An upload fails in the same state, so the check matches what put() needs
      Path source = Files.write(root.resolve("upload.bin"), new byte[] {7});
      assertThatThrownBy(() -> store.put(Sha256.of(new byte[] {7}), source, 1))
          .isInstanceOf(BlobStoreUnavailableException.class);
    } finally {
      objects.toFile().setWritable(true, false);
    }
    try (Stream<Path> staged = Files.list(root.resolve("tmp"))) {
      assertThat(staged).isEmpty();
    }
    store.checkAccess();
  }
}
