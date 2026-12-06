package org.openfitnessframework.off.catalogue.health;

import java.util.Objects;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;

/**
 * Component {@code storage} (critical): the blob store is reachable and accepts reads and writes,
 * checked without leaving any object behind ({@link BlobStore#checkAccess()}).
 */
public final class StorageHealth implements HealthCheck {

  /** The component's name. */
  public static final String NAME = "storage";

  private final BlobStore store;

  /**
   * Creates the check.
   *
   * @param store the configured blob store
   */
  public StorageHealth(BlobStore store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return true;
  }

  @Override
  public void check() throws ComponentDownException {
    try {
      store.checkAccess();
    } catch (BlobStoreUnavailableException e) {
      String message = e.getMessage();
      throw new ComponentDownException(message == null ? "blob store unavailable" : message);
    }
  }
}
