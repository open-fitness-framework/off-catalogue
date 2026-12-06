package org.openfitnessframework.off.catalogue.store;

import org.jspecify.annotations.Nullable;

/**
 * What a caller wants to store, besides the bytes.
 *
 * @param artifactType the specification name of the type, e.g. {@code profile}; checked against the
 *     closed list
 * @param mediaType the media type the bytes are served with
 * @param id the id to hold the artifact under; required for every type except evidence, refused for
 *     evidence
 * @param expectedDigest the digest the caller expects (64 lowercase hex), or null
 * @param document the summary of a profile or definition document (its id must equal {@code id});
 *     its {@code id} + {@code version} then names exactly this digest. Null for every other type;
 *     optional for profiles and definitions stored without publication checks
 */
public record StoreRequest(
    String artifactType,
    String mediaType,
    @Nullable String id,
    @Nullable String expectedDigest,
    @Nullable DocumentSummary document) {

  /**
   * A request without a document summary.
   *
   * @param artifactType the specification name of the type
   * @param mediaType the media type
   * @param id the id, or null for evidence
   * @param expectedDigest the expected digest, or null
   */
  public StoreRequest(
      String artifactType, String mediaType, @Nullable String id, @Nullable String expectedDigest) {
    this(artifactType, mediaType, id, expectedDigest, null);
  }
}
