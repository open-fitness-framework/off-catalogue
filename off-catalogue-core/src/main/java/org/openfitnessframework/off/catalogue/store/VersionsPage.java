package org.openfitnessframework.off.catalogue.store;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the refs held for an id, oldest first.
 *
 * @param refs the refs of this page
 * @param next the opaque cursor of the next page, or null on the last page
 */
public record VersionsPage(List<ArtifactRef> refs, @Nullable String next) {

  /** Copies the list. */
  public VersionsPage {
    refs = List.copyOf(refs);
  }
}
