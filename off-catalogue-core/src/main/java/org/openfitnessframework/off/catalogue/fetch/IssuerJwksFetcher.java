package org.openfitnessframework.off.catalogue.fetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Fetches the JWKS an issuer publishes at its issuer URI (PROJ-7): HTTPS only, also for hosts on
 * the allowlist, with every control of the {@link SafeFetcher}; the answer must be declared as
 * {@code application/jwk-set+json} or {@code application/json}. Keeps {@code java.net} inside this
 * package: callers pass the issuer as the string from the credential.
 */
public final class IssuerJwksFetcher {

  private static final Set<String> MEDIA_TYPES =
      Set.of("application/jwk-set+json", "application/json");

  private final SafeFetcher fetcher;

  /**
   * Creates the fetcher.
   *
   * @param fetcher the fetcher with the network controls
   */
  public IssuerJwksFetcher(SafeFetcher fetcher) {
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
  }

  /**
   * Fetches the document at an issuer URI.
   *
   * @param issuer the {@code issuer} of a credential, exactly as signed
   * @return the body of the answer
   * @throws FetchException if the fetch fails, a control refuses it or the media type is not a JWKS
   *     media type (permanent)
   */
  public byte[] fetch(String issuer) throws FetchException {
    URI uri;
    try {
      uri = new URI(issuer);
    } catch (URISyntaxException e) {
      throw new FetchException("not a valid URL");
    }
    if (!"https".equalsIgnoreCase(uri.getScheme())) {
      throw new FetchException("scheme other than https");
    }
    SafeFetcher.Document document = fetcher.fetchDocument(uri, false);
    if (!isJwksMediaType(document.contentType())) {
      throw new FetchException("media type is not a JWKS media type");
    }
    return document.body();
  }

  /**
   * Whether a {@code Content-Type} declares a JWKS: {@code application/jwk-set+json} or {@code
   * application/json}, compared case-insensitively, parameters allowed.
   *
   * @param contentType the header value, or null
   * @return true for a JWKS media type
   */
  static boolean isJwksMediaType(@Nullable String contentType) {
    if (contentType == null) {
      return false;
    }
    int semicolon = contentType.indexOf(';');
    String essence = semicolon < 0 ? contentType : contentType.substring(0, semicolon);
    return MEDIA_TYPES.contains(essence.strip().toLowerCase(Locale.ROOT));
  }

  /**
   * The parts of an issuer URI that may be logged: scheme, host and path, never the query or user
   * information.
   *
   * @param issuer the issuer
   * @return e.g. {@code https://issuer.example/jwks}, or {@code invalid} if it is not a URL with a
   *     host
   */
  public static String describe(String issuer) {
    try {
      URI uri = new URI(issuer);
      if (uri.getScheme() == null || uri.getHost() == null) {
        return "invalid";
      }
      return FetchPolicy.describe(uri);
    } catch (URISyntaxException e) {
      return "invalid";
    }
  }
}
