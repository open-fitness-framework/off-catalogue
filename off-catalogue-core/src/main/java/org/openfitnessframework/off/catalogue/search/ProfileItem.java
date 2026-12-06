package org.openfitnessframework.off.catalogue.search;

import java.util.List;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * One profile of a search (PROJ-8 AC-16).
 *
 * @param digest the profile digest
 * @param id the profile {@code id}
 * @param version the profile {@code version}
 * @param name the profile {@code name}
 * @param purposeId the profile's {@code purpose.id}
 * @param definitions the distinct definitions its requirements pin, in requirement order
 */
public record ProfileItem(
    Sha256 digest,
    String id,
    String version,
    String name,
    String purposeId,
    List<DefinitionRef> definitions) {

  /** Copies the list. */
  public ProfileItem {
    definitions = List.copyOf(definitions);
  }

  /**
   * A definition {@code ArtifactRef}.
   *
   * @param id the definition id
   * @param algorithm the digest algorithm
   * @param digest the digest value
   */
  public record DefinitionRef(String id, String algorithm, String digest) {}
}
