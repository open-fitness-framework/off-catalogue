package org.openfitnessframework.off.catalogue.e2e;

import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreContract;

/** AC-30: the blob store contract against MinIO of the test environment. */
class MinioBlobStoreContractE2EIT extends BlobStoreContract {

  @Override
  protected BlobStore store() {
    return TestEnvironment.blobStore();
  }
}
