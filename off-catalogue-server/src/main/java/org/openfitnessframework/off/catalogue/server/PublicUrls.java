package org.openfitnessframework.off.catalogue.server;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Builds the URLs the API hands out ({@code Location}, {@code href}, {@code next}): absolute from
 * the configured public base URL, otherwise root-relative.
 */
public final class PublicUrls {

  private final String base;

  private PublicUrls(String base) {
    this.base = base;
  }

  /**
   * Root-relative URLs.
   *
   * @return URLs such as {@code /artifacts/sha256/…}
   */
  public static PublicUrls relative() {
    return new PublicUrls("");
  }

  /**
   * URLs from a public base URL.
   *
   * @param baseUrl e.g. {@code https://catalogue.example.org} or {@code https://example.org/ofc/};
   *     null or blank for root-relative URLs
   * @return the builder
   * @throws IllegalArgumentException if the base URL is not an absolute http(s) URL without query
   *     or fragment
   */
  public static PublicUrls of(@Nullable String baseUrl) {
    if (baseUrl == null || baseUrl.isBlank()) {
      return relative();
    }
    URI uri;
    try {
      uri = new URI(baseUrl);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("The public base URL is not a URL.", e);
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!(scheme.equals("http") || scheme.equals("https"))
        || uri.getHost() == null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || uri.getRawUserInfo() != null) {
      throw new IllegalArgumentException(
          "The public base URL must be an absolute http or https URL without query or fragment.");
    }
    String text = baseUrl;
    while (text.endsWith("/")) {
      text = text.substring(0, text.length() - 1);
    }
    return new PublicUrls(text);
  }

  /**
   * The public base URL.
   *
   * @return the base URL without trailing slash, or null for root-relative URLs
   */
  public @Nullable String base() {
    return base.isEmpty() ? null : base;
  }

  /**
   * The URL of a path.
   *
   * @param path starting with {@code /}
   * @return the absolute or root-relative URL
   */
  public String url(String path) {
    return base + path;
  }

  /**
   * The byte URL of an artifact.
   *
   * @param hex the digest
   * @return {@code …/artifacts/sha256/<hex>}
   */
  public String artifactBytes(String hex) {
    return url("/artifacts/sha256/" + hex);
  }

  /**
   * Percent-encodes a query parameter value: everything except RFC 3986 unreserved characters.
   *
   * @param value the value
   * @return the encoded value
   */
  public static String encode(String value) {
    StringBuilder out = new StringBuilder();
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      char c = (char) (b & 0xff);
      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || c == '-'
          || c == '.'
          || c == '_'
          || c == '~') {
        out.append(c);
      } else {
        out.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xff));
      }
    }
    return out.toString();
  }
}
