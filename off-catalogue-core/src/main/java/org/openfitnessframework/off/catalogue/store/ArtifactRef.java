package org.openfitnessframework.off.catalogue.store;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * An artifact as held under an id: the {@code ArtifactRef} of the specification plus metadata.
 *
 * @param id the id
 * @param artifact the artifact
 * @param publisherLabel the publisher label recorded when this id + digest pair was added, or null
 * @param version the {@code version} of a published profile or definition, or null
 * @param withdrawnAt when the digest was withdrawn from search (PROJ-12), or null
 */
public record ArtifactRef(
    String id,
    Artifact artifact,
    @Nullable String publisherLabel,
    @Nullable String version,
    @Nullable Instant withdrawnAt) {

  /**
   * A ref of a digest that is not withdrawn.
   *
   * @param id the id
   * @param artifact the artifact
   * @param publisherLabel the publisher label of the id + digest pair, or null
   * @param version the version of a profile or definition, or null
   */
  public ArtifactRef(
      String id, Artifact artifact, @Nullable String publisherLabel, @Nullable String version) {
    this(id, artifact, publisherLabel, version, null);
  }
}
