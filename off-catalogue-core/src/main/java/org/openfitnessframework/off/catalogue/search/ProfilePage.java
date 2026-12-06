package org.openfitnessframework.off.catalogue.search;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a profile search, newest stored first, then by digest.
 *
 * @param items the profiles of this page
 * @param next the opaque cursor of the next page, or null on the last page
 */
public record ProfilePage(List<ProfileItem> items, @Nullable String next) {

  /** Copies the list. */
  public ProfilePage {
    items = List.copyOf(items);
  }
}
