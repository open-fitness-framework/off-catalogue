package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The behaviour every {@link BlobStore} has (AC-30): write-once, streamed read, a missing object
 * reported as missing. Run against the filesystem store in every build and against MinIO in the CI
 * test environment ({@code off-catalogue-e2e}).
 */
public abstract class BlobStoreContract {

  /** Temporary directory for source files. */
  @TempDir protected Path files;

  /**
   * The store under test, fresh or shared; every test uses new random content.
   *
   * @return the store
   */
  protected abstract BlobStore store();

  private final Random random = new Random();

  /**
   * Writes random bytes to a file.
   *
   * @param size number of bytes
   * @return the file
   * @throws IOException if writing fails
   */
  protected Path randomFile(int size) throws IOException {
    byte[] bytes = new byte[size];
    random.nextBytes(bytes);
    Path file = Files.createTempFile(files, "blob", ".bin");
    Files.write(file, bytes);
    return file;
  }

  private static Sha256 digestOf(Path file) throws IOException {
    return Sha256.of(Files.readAllBytes(file));
  }

  private static Sha256 hashStream(InputStream in) throws IOException {
    MessageDigest md = Sha256.newMessageDigest();
    byte[] buffer = new byte[8192];
    int n;
    while ((n = in.read(buffer)) >= 0) {
      md.update(buffer, 0, n);
    }
    return Sha256.ofBytes(md.digest());
  }

  @Test
  void storesAndStreamsTheExactBytes() throws IOException {
    Path file = randomFile(3 * 1024 * 1024 + 17);
    Sha256 digest = digestOf(file);

    assertThat(store().put(digest, file, Files.size(file))).isEqualTo(BlobStore.PutOutcome.CREATED);
    assertThat(store().exists(digest)).isTrue();
    try (InputStream in = store().open(digest)) {
      assertThat(hashStream(in)).isEqualTo(digest);
    }
  }

  @Test
  void isWriteOnce() throws IOException {
    Path file = randomFile(1024);
    Sha256 digest = digestOf(file);
    store().put(digest, file, Files.size(file));

    // Different bytes under the same key are never written: the first object stays
    Path other = randomFile(2048);
    assertThat(store().put(digest, other, Files.size(other)))
        .isEqualTo(BlobStore.PutOutcome.ALREADY_EXISTS);
    try (InputStream in = store().open(digest)) {
      assertThat(in.readAllBytes()).isEqualTo(Files.readAllBytes(file));
    }
  }

  @Test
  void storesAnEmptyObject() throws IOException {
    Path file = Files.createTempFile(files, "empty", ".bin");
    Sha256 digest = digestOf(file);
    // The empty object may be shared by several tests on a shared store
    assertThat(store().put(digest, file, 0)).isNotNull();
    try (InputStream in = store().open(digest)) {
      assertThat(in.readAllBytes()).isEmpty();
    }
  }

  @Test
  void checksAccessWithoutLeavingAnObject() {
    BlobStore store = store();
    store.checkAccess();
    store.checkAccess();

    // The S3 probe key: a digest nobody can produce
    assertThat(store.exists(new Sha256("0".repeat(64)))).isFalse();
  }

  @Test
  void reportsAMissingObjectAsMissing() {
    Sha256 missing = Sha256.of(("missing-" + random.nextLong()).getBytes(StandardCharsets.UTF_8));

    assertThat(store().exists(missing)).isFalse();
    assertThatThrownBy(() -> store().open(missing)).isInstanceOf(BlobNotFoundException.class);
  }

  @Test
  void closingEarlyReleasesTheStream() throws IOException {
    Path file = randomFile(2 * 1024 * 1024);
    Sha256 digest = digestOf(file);
    store().put(digest, file, Files.size(file));

    try (InputStream in = store().open(digest)) {
      assertThat(in.readNBytes(10)).hasSize(10);
    }
    // The store still works afterwards
    try (InputStream in = store().open(digest)) {
      assertThat(hashStream(in)).isEqualTo(digest);
    }
  }

  @Test
  void concurrentPutsKeepOneObject() throws Exception {
    Path file = randomFile(512 * 1024);
    Sha256 digest = digestOf(file);
    long size = Files.size(file);
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Callable<BlobStore.PutOutcome>> calls = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        calls.add(() -> store().put(digest, file, size));
      }
      List<BlobStore.PutOutcome> outcomes = new ArrayList<>();
      for (Future<BlobStore.PutOutcome> f : pool.invokeAll(calls)) {
        outcomes.add(f.get());
      }
      assertThat(outcomes).contains(BlobStore.PutOutcome.CREATED).hasSize(4);
    } finally {
      pool.shutdown();
    }
    try (InputStream in = store().open(digest)) {
      assertThat(hashStream(in)).isEqualTo(digest);
    }
  }

  /** PROJ-12: a legal deletion removes the bytes; deleting a missing object is harmless. */
  @Test
  void deletesAnObjectAndAMissingOneIsHarmless() throws IOException {
    Path file = randomFile(1024);
    Sha256 digest = digestOf(file);
    BlobStore store = store();
    store.put(digest, file, 1024);
    store.delete(digest);
    assertThat(store.exists(digest)).isFalse();
    assertThatThrownBy(() -> store.open(digest)).isInstanceOf(BlobNotFoundException.class);
    store.delete(digest);
    // Stored again after the deletion was lifted
    assertThat(store.put(digest, file, 1024)).isEqualTo(BlobStore.PutOutcome.CREATED);
  }
}
