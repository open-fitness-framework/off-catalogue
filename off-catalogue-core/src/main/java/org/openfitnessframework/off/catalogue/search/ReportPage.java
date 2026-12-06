package org.openfitnessframework.off.catalogue.search;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a report search, newest stored first, then by digest.
 *
 * @param items the reports of this page
 * @param next the opaque cursor of the next page, or null on the last page
 * @param requirementIds the requirement ids of the searched profile in order, so that {@link
 *     ReportItem#matches()} can be named; empty without a profile
 */
public record ReportPage(
    List<ReportItem> items, @Nullable String next, List<String> requirementIds) {

  /** Copies the lists. */
  public ReportPage {
    items = List.copyOf(items);
    requirementIds = List.copyOf(requirementIds);
  }
}
