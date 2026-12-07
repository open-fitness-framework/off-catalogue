package org.openfitnessframework.off.catalogue.server;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.Sha256;

/** A blob store that can be switched to "unavailable" and counts open streams. */
final class SwitchableBlobStore implements BlobStore {

  private final BlobStore delegate;
  volatile boolean unavailable;
  volatile boolean configurationProblem;
  final AtomicInteger openStreams = new AtomicInteger();

  SwitchableBlobStore(BlobStore delegate) {
    this.delegate = delegate;
  }

  private void check() {
    if (unavailable) {
      throw new BlobStoreUnavailableException(
          configurationProblem ? "S3 error AccessDenied (HTTP 403)" : "S3 not reachable",
          configurationProblem,
          null);
    }
  }

  @Override
  public PutOutcome put(Sha256 digest, Path source, long size) {
    check();
    return delegate.put(digest, source, size);
  }

  @Override
  public InputStream open(Sha256 digest) {
    check();
    InputStream in = delegate.open(digest);
    openStreams.incrementAndGet();
    return new FilterInputStream(in) {
      private boolean closed;

      @Override
      public void close() throws IOException {
        if (!closed) {
          closed = true;
          openStreams.decrementAndGet();
        }
        super.close();
      }
    };
  }

  @Override
  public boolean exists(Sha256 digest) {
    check();
    return delegate.exists(digest);
  }

  @Override
  public void delete(Sha256 digest) {
    check();
    delegate.delete(digest);
  }

  @Override
  public void checkAccess() {
    check();
    delegate.checkAccess();
  }

  @Override
  public String kind() {
    return delegate.kind();
  }
}
