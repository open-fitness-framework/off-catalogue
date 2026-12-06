package org.openfitnessframework.off.catalogue.store;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the catalogue keeps about a published profile or assertion definition besides its bytes:
 * copies of members of the document, for the metadata and the versions list.
 *
 * @param type {@link ArtifactType#PROFILE} or {@link ArtifactType#DEFINITION}
 * @param id the document's {@code id}
 * @param version the document's {@code version}, an opaque string compared exactly
 * @param name the document's {@code name}
 * @param kind the definition's {@code kind} ({@code test} or {@code measurement}); null for a
 *     profile
 * @param purposeId the profile's {@code purpose.id}; null for a definition
 */
public record DocumentSummary(
    ArtifactType type,
    String id,
    String version,
    String name,
    @Nullable String kind,
    @Nullable String purposeId) {

  /** The longest {@code version} the catalogue holds. */
  public static final int MAX_VERSION_LENGTH = 255;

  /**
   * Checks the components.
   *
   * @throws IllegalArgumentException if the type is not profile or definition, or kind and purpose
   *     do not fit the type
   */
  public DocumentSummary {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(name, "name");
    if (type == ArtifactType.DEFINITION) {
      if (kind == null || purposeId != null) {
        throw new IllegalArgumentException("A definition has a kind and no purpose.");
      }
    } else if (type == ArtifactType.PROFILE) {
      if (purposeId == null || kind != null) {
        throw new IllegalArgumentException("A profile has a purpose and no kind.");
      }
    } else {
      throw new IllegalArgumentException("Only profiles and definitions have a summary.");
    }
  }

  /**
   * The summary of a definition.
   *
   * @param id the {@code id}
   * @param version the {@code version}
   * @param name the {@code name}
   * @param kind the {@code kind}
   * @return the summary
   */
  public static DocumentSummary definition(String id, String version, String name, String kind) {
    return new DocumentSummary(ArtifactType.DEFINITION, id, version, name, kind, null);
  }

  /**
   * The summary of a profile.
   *
   * @param id the {@code id}
   * @param version the {@code version}
   * @param name the {@code name}
   * @param purposeId the {@code purpose.id}
   * @return the summary
   */
  public static DocumentSummary profile(String id, String version, String name, String purposeId) {
    return new DocumentSummary(ArtifactType.PROFILE, id, version, name, null, purposeId);
  }
}
