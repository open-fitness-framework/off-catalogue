package org.openfitnessframework.off.catalogue.search;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the definitions list, by id (byte order), then storage time and digest.
 *
 * @param items the definitions of this page
 * @param next the opaque cursor of the next page, or null on the last page
 */
public record DefinitionPage(List<DefinitionItem> items, @Nullable String next) {

  /** Copies the list. */
  public DefinitionPage {
    items = List.copyOf(items);
  }
}
