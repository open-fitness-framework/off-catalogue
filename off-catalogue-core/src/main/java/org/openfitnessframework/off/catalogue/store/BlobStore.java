package org.openfitnessframework.off.catalogue.store;

import java.io.InputStream;
import java.nio.file.Path;

/**
 * Content-addressed, write-once storage for the bytes of the blob-store artifact types, under the
 * key {@code sha256/<hex>}.
 */
public interface BlobStore {

  /** Result of {@link #put}. */
  enum PutOutcome {
    /** The object was written. */
    CREATED,
    /** An object with this key already existed; it was not touched. */
    ALREADY_EXISTS
  }

  /**
   * Writes the object once. If the key exists, nothing is written: the key is the digest, so the
   * bytes are the same. A final key never holds partial bytes.
   *
   * @param digest the digest of the file's content (checked by the caller)
   * @param source a complete file with the bytes
   * @param size the file's size
   * @return whether the object was written
   * @throws BlobStoreUnavailableException if the store cannot be used
   */
  PutOutcome put(Sha256 digest, Path source, long size);

  /**
   * Opens the object as a stream. Closing the stream before its end releases the connection without
   * reading the rest.
   *
   * @param digest the key
   * @return the bytes, streamed
   * @throws BlobNotFoundException if the object does not exist
   * @throws BlobStoreUnavailableException if the store cannot be used
   */
  InputStream open(Sha256 digest);

  /**
   * Checks whether the object exists, without reading it.
   *
   * @param digest the key
   * @return true if it exists
   * @throws BlobStoreUnavailableException if the store cannot be used
   */
  boolean exists(Sha256 digest);

  /**
   * Removes the object for good, for a legal deletion (PROJ-12): in a versioned S3 bucket every
   * version and delete marker of the key, bypassing governance-mode retention. Never called by
   * {@code ofc serve}; the deletion command runs with a credential that may do this. Removing an
   * object that does not exist changes nothing.
   *
   * @param digest the key
   * @throws BlobStoreUnavailableException if the store cannot be used or refuses the deletion
   */
  void delete(Sha256 digest);

  /**
   * Checks that the store is reachable and accepts reads and writes with the configured access,
   * without leaving any object behind (also with S3 object lock). Used by the health check.
   *
   * @throws BlobStoreUnavailableException if the store cannot be used; the message names the cause
   *     and never contains a credential
   */
  void checkAccess();

  /**
   * The kind of store, logged as the storage location.
   *
   * @return {@code s3} or {@code file}
   */
  String kind();
}
