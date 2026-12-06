package org.openfitnessframework.off.catalogue.store;

/**
 * An artifact as held under an id: the {@code ArtifactRef} of the specification plus metadata.
 *
 * @param id the id
 * @param artifact the artifact
 */
public record ArtifactRef(String id, Artifact artifact) {}
