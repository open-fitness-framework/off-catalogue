package org.openfitnessframework.off.catalogue.store;

import org.jspecify.annotations.Nullable;

/**
 * An artifact as held under an id: the {@code ArtifactRef} of the specification plus metadata.
 *
 * @param id the id
 * @param artifact the artifact
 * @param publisherLabel the publisher label recorded when this id + digest pair was added, or null
 * @param version the {@code version} of a published profile or definition, or null
 */
public record ArtifactRef(
    String id, Artifact artifact, @Nullable String publisherLabel, @Nullable String version) {}
