package org.openfitnessframework.off.catalogue.issuer;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the directory, sorted by issuer URI in byte order.
 *
 * @param entries the entries of this page
 * @param next the opaque cursor of the next page, or null on the last page
 */
public record IssuerPage(List<IssuerEntry> entries, @Nullable String next) {

  /** Copies the list. */
  public IssuerPage {
    entries = List.copyOf(entries);
  }
}
