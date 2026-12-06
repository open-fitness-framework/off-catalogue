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
 */
public record StoreRequest(
    String artifactType, String mediaType, @Nullable String id, @Nullable String expectedDigest) {}
