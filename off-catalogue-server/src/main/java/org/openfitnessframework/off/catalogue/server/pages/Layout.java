package org.openfitnessframework.off.catalogue.server.pages;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.PublicUrls;

/**
 * What every page shows around its content: the title, the current section of the navigation and
 * the operator details of the footer.
 *
 * @param title the page title (without the site name)
 * @param section the current navigation entry ({@code profiles}, {@code definitions}, {@code
 *     issuers}, {@code reports}), or null
 * @param operator the operator details
 * @param urls builder of the page URLs
 */
public record Layout(
    String title, @Nullable String section, OperatorSettings operator, PublicUrls urls) {

  /** The specification the catalogue implements. */
  public static final String SPECIFICATION_URL =
      "https://github.com/open-fitness-framework/off-specification";

  /** Checks the values. */
  public Layout {
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(operator, "operator");
    Objects.requireNonNull(urls, "urls");
  }

  /**
   * The URL of a path of the catalogue.
   *
   * @param path starting with {@code /}
   * @return absolute with a public base URL, otherwise root-relative
   */
  public String url(String path) {
    return urls.url(path);
  }

  /**
   * The {@code aria-current} value of a navigation entry.
   *
   * @param name the entry
   * @return {@code page} for the current entry, otherwise null (no attribute)
   */
  public @Nullable String current(String name) {
    return name.equals(section) ? "page" : null;
  }
}
