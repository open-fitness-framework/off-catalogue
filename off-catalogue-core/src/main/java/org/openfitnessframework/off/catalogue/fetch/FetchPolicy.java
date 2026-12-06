package org.openfitnessframework.off.catalogue.fetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The limits of every fetch and the allowlist ({@code OFC_FETCH_ALLOWED_HOSTS}): hosts that may
 * resolve to private addresses and, where the caller allows it, use plain HTTP.
 *
 * @param allowedHosts host names or IP literals, lowercase, IPv6 without brackets
 * @param maxBytes the largest response body accepted
 * @param timeout time limit of one fetch, redirects included
 */
public record FetchPolicy(Set<String> allowedHosts, int maxBytes, Duration timeout) {

  /** Default size limit: 64 KiB. */
  public static final int DEFAULT_MAX_BYTES = 64 * 1024;

  /** Default time limit: 5 seconds. */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

  /** Most redirects followed. */
  public static final int MAX_REDIRECTS = 3;

  /** Validates and copies. */
  public FetchPolicy {
    allowedHosts = Set.copyOf(allowedHosts);
    Objects.requireNonNull(timeout, "timeout");
    if (maxBytes < 1) {
      throw new IllegalArgumentException("The size limit must be positive.");
    }
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("The time limit must be positive.");
    }
  }

  /**
   * Parses a comma-separated allowlist; blanks are ignored, entries compared case-insensitively.
   *
   * @param list e.g. {@code gateway,10.0.0.5}, or null for none
   * @return the normalised hosts
   * @throws IllegalArgumentException if an entry contains characters a host cannot have
   */
  public static Set<String> parseAllowedHosts(@Nullable String list) {
    Set<String> hosts = new LinkedHashSet<>();
    if (list == null) {
      return hosts;
    }
    for (String entry : list.split(",", -1)) {
      String host = normalise(entry.trim());
      if (host.isEmpty()) {
        continue;
      }
      if (!host.matches("[a-z0-9._:\\-]+")) {
        throw new IllegalArgumentException("Invalid host on the fetch allowlist.");
      }
      hosts.add(host);
    }
    return hosts;
  }

  private static String normalise(String host) {
    String lower = host.toLowerCase(Locale.ROOT);
    if (lower.startsWith("[") && lower.endsWith("]")) {
      lower = lower.substring(1, lower.length() - 1);
    }
    return lower;
  }

  /**
   * Whether a host is on the allowlist.
   *
   * @param host the host of a URL (IPv6 with or without brackets)
   * @return true if allowlisted
   */
  public boolean isAllowed(String host) {
    return allowedHosts.contains(normalise(host));
  }

  /**
   * Checks a URL before it is fetched: absolute, {@code https} (or {@code http} for an allowlisted
   * host when {@code plainHttp} is true), with a host and without user information.
   *
   * @param url the URL
   * @param plainHttp whether plain HTTP is allowed for allowlisted hosts
   * @return the URL without fragment
   * @throws FetchException if the URL is refused
   */
  public URI check(String url, boolean plainHttp) throws FetchException {
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw new FetchException("not a valid URL");
    }
    return check(uri, plainHttp);
  }

  /**
   * Checks a URL before it is fetched, see {@link #check(String, boolean)}.
   *
   * @param uri the URL
   * @param plainHttp whether plain HTTP is allowed for allowlisted hosts
   * @return the URL without fragment
   * @throws FetchException if the URL is refused
   */
  public URI check(URI uri, boolean plainHttp) throws FetchException {
    if (!uri.isAbsolute() || uri.isOpaque()) {
      throw new FetchException("not an absolute URL");
    }
    String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
    String host = uri.getHost();
    if (host == null || host.isEmpty()) {
      throw new FetchException("URL without host");
    }
    if (uri.getRawUserInfo() != null) {
      throw new FetchException("URL with user information");
    }
    switch (scheme) {
      case "https" -> {}
      case "http" -> {
        if (!plainHttp || !isAllowed(host)) {
          throw new FetchException("plain http for a host that is not on the allowlist");
        }
      }
      default -> throw new FetchException("scheme other than https and http");
    }
    String path = uri.getRawPath();
    String query = uri.getRawQuery();
    try {
      return new URI(
          scheme
              + "://"
              + uri.getRawAuthority()
              + (path == null || path.isEmpty() ? "/" : path)
              + (query == null ? "" : "?" + query));
    } catch (URISyntaxException e) {
      throw new FetchException("not a valid URL");
    }
  }

  /**
   * The parts of a URL that may be logged: scheme, host and path, never the query.
   *
   * @param uri the URL
   * @return e.g. {@code https://gateway.example/jwks.json}
   */
  public static String describe(URI uri) {
    String path = uri.getRawPath();
    return uri.getScheme() + "://" + uri.getHost() + (path == null || path.isEmpty() ? "/" : path);
  }
}
