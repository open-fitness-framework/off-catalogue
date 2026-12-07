package org.openfitnessframework.off.catalogue.store;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Supplier;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;

/**
 * A {@link BlobStore} that counts its operations in {@code ofc_blob_store_operations_total}:
 * operation {@code put}, {@code open}, {@code exists}, {@code delete} or {@code check}; result
 * {@code created}, {@code exists}, {@code found}, {@code not_found}, {@code success} or {@code
 * failure}.
 */
public final class MeteredBlobStore implements BlobStore, AutoCloseable {

  private final BlobStore delegate;

  /**
   * Wraps a store.
   *
   * @param delegate the store that does the work
   */
  public MeteredBlobStore(BlobStore delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
  }

  @Override
  public PutOutcome put(Sha256 digest, Path source, long size) {
    PutOutcome outcome = counted("put", () -> delegate.put(digest, source, size));
    count("put", outcome == PutOutcome.CREATED ? "created" : "exists");
    return outcome;
  }

  @Override
  public InputStream open(Sha256 digest) {
    try {
      InputStream in = counted("open", () -> delegate.open(digest));
      count("open", "found");
      return in;
    } catch (BlobNotFoundException e) {
      count("open", "not_found");
      throw e;
    }
  }

  @Override
  public boolean exists(Sha256 digest) {
    boolean exists = counted("exists", () -> delegate.exists(digest));
    count("exists", exists ? "found" : "not_found");
    return exists;
  }

  @Override
  public void delete(Sha256 digest) {
    Boolean unused =
        counted(
            "delete",
            () -> {
              delegate.delete(digest);
              return Boolean.TRUE;
            });
    count("delete", CatalogueMetrics.SUCCESS);
  }

  @Override
  public void checkAccess() {
    Boolean unused =
        counted(
            "check",
            () -> {
              delegate.checkAccess();
              return Boolean.TRUE;
            });
    count("check", CatalogueMetrics.SUCCESS);
  }

  @Override
  public String kind() {
    return delegate.kind();
  }

  /** Closes the wrapped store if it holds resources. */
  @Override
  public void close() {
    if (delegate instanceof AutoCloseable closeable) {
      try {
        closeable.close();
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        if (e instanceof InterruptedException) {
          Thread.currentThread().interrupt();
        }
        throw new IllegalStateException("closing the blob store failed", e);
      }
    }
  }

  /** Runs the operation; a failure other than a missing object counts as {@code failure}. */
  private static <T> T counted(String operation, Supplier<T> call) {
    try {
      return call.get();
    } catch (BlobNotFoundException e) {
      throw e;
    } catch (RuntimeException e) {
      count(operation, CatalogueMetrics.FAILURE);
      throw e;
    }
  }

  private static void count(String operation, String result) {
    CatalogueMetrics.BLOB_STORE_OPERATIONS.labelValues(operation, result).inc();
  }
}
