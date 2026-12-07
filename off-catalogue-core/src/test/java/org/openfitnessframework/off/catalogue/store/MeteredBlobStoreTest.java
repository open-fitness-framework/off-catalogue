package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;

class MeteredBlobStoreTest {

  @TempDir Path temp;

  private static double count(String operation, String result) {
    return CatalogueMetrics.BLOB_STORE_OPERATIONS.labelValues(operation, result).get();
  }

  @Test
  void countsEveryOperationByResult() throws Exception {
    MeteredBlobStore store = new MeteredBlobStore(new FileBlobStore(temp.resolve("blobs")));
    byte[] bytes = "metered".getBytes(StandardCharsets.UTF_8);
    Sha256 digest = Sha256.of(bytes);
    Path file = Files.write(temp.resolve("in"), bytes);
    double created = count("put", "created");
    double exists = count("put", "exists");
    double found = count("open", "found");
    double notFound = count("open", "not_found");
    double existsFound = count("exists", "found");
    double existsMissing = count("exists", "not_found");
    double check = count("check", CatalogueMetrics.SUCCESS);

    assertThat(store.put(digest, file, bytes.length)).isEqualTo(BlobStore.PutOutcome.CREATED);
    assertThat(store.put(digest, file, bytes.length))
        .isEqualTo(BlobStore.PutOutcome.ALREADY_EXISTS);
    try (InputStream in = store.open(digest)) {
      assertThat(in.readAllBytes()).isEqualTo(bytes);
    }
    Sha256 other = Sha256.of(new byte[] {1});
    assertThatThrownBy(() -> store.open(other)).isInstanceOf(BlobNotFoundException.class);
    assertThat(store.exists(digest)).isTrue();
    assertThat(store.exists(other)).isFalse();
    store.checkAccess();
    double deleted = count("delete", CatalogueMetrics.SUCCESS);
    store.delete(digest);
    assertThat(store.exists(digest)).isFalse();
    assertThat(count("delete", CatalogueMetrics.SUCCESS) - deleted).isEqualTo(1);

    assertThat(count("put", "created") - created).isEqualTo(1);
    assertThat(count("put", "exists") - exists).isEqualTo(1);
    assertThat(count("open", "found") - found).isEqualTo(1);
    assertThat(count("open", "not_found") - notFound).isEqualTo(1);
    assertThat(count("exists", "found") - existsFound).isEqualTo(1);
    assertThat(count("exists", "not_found") - existsMissing).isEqualTo(2);
    assertThat(count("check", CatalogueMetrics.SUCCESS) - check).isEqualTo(1);
    assertThat(store.kind()).isEqualTo("file");
    store.close();
  }

  @Test
  void countsFailuresAndClosesTheStoreItWraps() {
    AtomicBoolean closed = new AtomicBoolean();
    MeteredBlobStore store = new MeteredBlobStore(new Failing(closed));
    double before = count("check", CatalogueMetrics.FAILURE);
    double openBefore = count("open", CatalogueMetrics.FAILURE);
    double deleteBefore = count("delete", CatalogueMetrics.FAILURE);
    assertThatThrownBy(() -> store.delete(Sha256.of(new byte[0])))
        .isInstanceOf(BlobStoreUnavailableException.class);
    assertThat(count("delete", CatalogueMetrics.FAILURE) - deleteBefore).isEqualTo(1);

    assertThatThrownBy(store::checkAccess).isInstanceOf(BlobStoreUnavailableException.class);
    assertThatThrownBy(() -> store.open(Sha256.of(new byte[0])))
        .isInstanceOf(BlobStoreUnavailableException.class);
    store.close();

    assertThat(count("check", CatalogueMetrics.FAILURE) - before).isEqualTo(1);
    assertThat(count("open", CatalogueMetrics.FAILURE) - openBefore).isEqualTo(1);
    assertThat(closed).isTrue();
  }

  @Test
  void aFailingCloseIsReportedUnchecked() {
    MeteredBlobStore store = new MeteredBlobStore(new ThrowingClose());
    assertThatThrownBy(store::close).isInstanceOf(IllegalStateException.class);
  }

  /** A store that is always down. */
  private record Failing(AtomicBoolean closed) implements BlobStore, AutoCloseable {
    @Override
    public PutOutcome put(Sha256 digest, Path source, long size) {
      throw down();
    }

    @Override
    public InputStream open(Sha256 digest) {
      throw down();
    }

    @Override
    public boolean exists(Sha256 digest) {
      throw down();
    }

    @Override
    public void delete(Sha256 digest) {
      throw down();
    }

    @Override
    public void checkAccess() {
      throw down();
    }

    @Override
    public String kind() {
      return "test";
    }

    @Override
    public void close() {
      closed.set(true);
    }

    private static BlobStoreUnavailableException down() {
      return new BlobStoreUnavailableException("down", false, null);
    }
  }

  /** A store whose close fails with a checked exception. */
  private static final class ThrowingClose implements BlobStore, AutoCloseable {
    @Override
    public PutOutcome put(Sha256 digest, Path source, long size) {
      return PutOutcome.CREATED;
    }

    @Override
    public InputStream open(Sha256 digest) {
      return new ByteArrayInputStream(new byte[0]);
    }

    @Override
    public boolean exists(Sha256 digest) {
      return false;
    }

    @Override
    public void delete(Sha256 digest) {}

    @Override
    public void checkAccess() {}

    @Override
    public String kind() {
      return "test";
    }

    @Override
    public void close() throws java.io.IOException {
      throw new java.io.IOException("cannot close");
    }
  }
}
