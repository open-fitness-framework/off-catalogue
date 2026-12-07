package org.openfitnessframework.off.catalogue.server.cli;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.fetch.TrustedCertificates;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;

/**
 * Gateway and fetch options of {@code ofc serve}; each also has an {@code OFC_…} variable. Issuer,
 * audience and JWKS URL are all set (gateway on) or none (writes off).
 */
final class GatewayOptions {

  private static final Logger LOG = LoggerFactory.getLogger(GatewayOptions.class);

  @Option(
      names = "--gateway-issuer",
      paramLabel = "<iss>",
      defaultValue = "${env:OFC_GATEWAY_ISSUER}",
      description = "Expected iss of gateway tokens (env OFC_GATEWAY_ISSUER).")
  @Nullable String issuer;

  @Option(
      names = "--gateway-audience",
      paramLabel = "<aud>",
      defaultValue = "${env:OFC_GATEWAY_AUDIENCE}",
      description = "Expected aud of gateway tokens (env OFC_GATEWAY_AUDIENCE).")
  @Nullable String audience;

  @Option(
      names = "--gateway-jwks-url",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_GATEWAY_JWKS_URL}",
      description =
          "JWKS URL of the gateway; https, or http for a host on the fetch allowlist"
              + " (env OFC_GATEWAY_JWKS_URL).")
  @Nullable String jwksUrl;

  @Option(
      names = "--gateway-role-claim",
      paramLabel = "<claim>",
      defaultValue = "${env:OFC_GATEWAY_ROLE_CLAIM:-roles}",
      description = "Claim with the caller's roles (env OFC_GATEWAY_ROLE_CLAIM, default roles).")
  String roleClaim = GatewaySettings.DEFAULT_ROLE_CLAIM;

  @Option(
      names = "--gateway-role-value",
      paramLabel = "<role>",
      defaultValue = "${env:OFC_GATEWAY_ROLE_VALUE:-ofc:publish}",
      description =
          "Role that makes a caller a publisher (env OFC_GATEWAY_ROLE_VALUE, default ofc:publish).")
  String roleValue = GatewaySettings.DEFAULT_ROLE_VALUE;

  @Option(
      names = "--gateway-publisher-label-claim",
      paramLabel = "<claim>",
      defaultValue = "${env:OFC_GATEWAY_PUBLISHER_LABEL_CLAIM}",
      description =
          "Claim with the publisher's public label; no labels without it"
              + " (env OFC_GATEWAY_PUBLISHER_LABEL_CLAIM).")
  @Nullable String labelClaim;

  @Option(
      names = "--gateway-jwks-max-age",
      paramLabel = "<duration>",
      defaultValue = "${env:OFC_GATEWAY_JWKS_MAX_AGE:-1h}",
      description =
          "How long a fetched gateway JWKS may be used when refetches fail"
              + " (env OFC_GATEWAY_JWKS_MAX_AGE, default 1h).")
  String jwksMaxAge = "1h";

  @Option(
      names = "--fetch-allowed-hosts",
      paramLabel = "<hosts>",
      defaultValue = "${env:OFC_FETCH_ALLOWED_HOSTS}",
      description =
          "Comma-separated hosts that may resolve to private addresses (and serve the gateway"
              + " JWKS over http) (env OFC_FETCH_ALLOWED_HOSTS).")
  @Nullable String allowedHosts;

  @Option(
      names = "--fetch-max-bytes",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_FETCH_MAX_BYTES:-65536}",
      description = "Size limit of a fetched document (env OFC_FETCH_MAX_BYTES, default 65536).")
  int maxBytes = FetchPolicy.DEFAULT_MAX_BYTES;

  @Option(
      names = "--fetch-timeout",
      paramLabel = "<duration>",
      defaultValue = "${env:OFC_FETCH_TIMEOUT:-5s}",
      description = "Time limit of one fetch (env OFC_FETCH_TIMEOUT, default 5s).")
  String timeout = "5s";

  @Option(
      names = "--fetch-ca-file",
      paramLabel = "<file>",
      defaultValue = "${env:OFC_FETCH_CA_FILE}",
      description =
          "PEM file with CA certificates trusted for JWKS fetches in addition to the JDK's"
              + " (env OFC_FETCH_CA_FILE).")
  @Nullable String caFile;

  /**
   * The configured gateway: its authenticator, the JWKS cache to start and stop (if any), and the
   * fetcher with the network controls, shared with the issuer JWKS fetches of PROJ-7.
   */
  record Gateway(Authenticator authenticator, @Nullable JwksCache cache, SafeFetcher fetcher) {}

  /**
   * Builds the gateway from the options; nothing is fetched here.
   *
   * @param spec the command, for usage errors
   * @param clock the clock for tokens and the cache
   * @return the gateway
   * @throws ParameterException (exit code 2) if the configuration is incomplete or invalid
   */
  Gateway create(CommandSpec spec, Clock clock) {
    FetchPolicy policy = fetchPolicy(spec);
    SafeFetcher fetcher = fetcher(spec, policy);
    String iss = blankToNull(issuer);
    String aud = blankToNull(audience);
    String url = blankToNull(jwksUrl);
    if (iss == null && aud == null && url == null) {
      LOG.atInfo().setMessage("gateway.not_configured").log();
      return new Gateway(Authenticator.notConfigured(), null, fetcher);
    }
    List<String> missing = new ArrayList<>();
    if (iss == null) {
      missing.add("OFC_GATEWAY_ISSUER");
    }
    if (aud == null) {
      missing.add("OFC_GATEWAY_AUDIENCE");
    }
    if (url == null) {
      missing.add("OFC_GATEWAY_JWKS_URL");
    }
    if (iss == null || aud == null || url == null) {
      throw usage(
          spec,
          "Incomplete gateway configuration: set all three of OFC_GATEWAY_ISSUER,"
              + " OFC_GATEWAY_AUDIENCE and OFC_GATEWAY_JWKS_URL, or none. Missing: "
              + String.join(", ", missing)
              + ".");
    }
    URI jwks;
    try {
      jwks = policy.check(url, true);
    } catch (FetchException e) {
      throw usage(spec, "Invalid OFC_GATEWAY_JWKS_URL: " + e.getMessage() + ".");
    }
    Duration maxAge = duration(spec, jwksMaxAge, "OFC_GATEWAY_JWKS_MAX_AGE");
    String role = roleClaim.isBlank() ? GatewaySettings.DEFAULT_ROLE_CLAIM : roleClaim;
    String value = roleValue.isBlank() ? GatewaySettings.DEFAULT_ROLE_VALUE : roleValue;
    GatewaySettings settings =
        new GatewaySettings(iss, aud, jwks, role, value, blankToNull(labelClaim), maxAge);
    String description = FetchPolicy.describe(jwks);
    JwksCache cache =
        new JwksCache(
            () -> fetcher.fetch(jwks, true),
            description,
            "gateway",
            clock,
            JwksCache.Settings.withMaxAge(maxAge));
    LOG.atInfo()
        .setMessage("gateway.configured")
        .addKeyValue("issuer", iss)
        .addKeyValue("jwks", description)
        .log();
    return new Gateway(
        Authenticator.gateway(new TokenVerifier(settings, cache::find), clock), cache, fetcher);
  }

  private SafeFetcher fetcher(CommandSpec spec, FetchPolicy policy) {
    String file = blankToNull(caFile);
    if (file == null) {
      return new SafeFetcher(policy);
    }
    SSLSocketFactory tls;
    try {
      tls = TrustedCertificates.socketFactory(Path.of(file));
    } catch (IllegalArgumentException e) {
      throw usage(spec, "Invalid OFC_FETCH_CA_FILE: " + e.getMessage() + ".");
    }
    LOG.atInfo().setMessage("fetch.ca_file_loaded").log();
    return new SafeFetcher(policy, InetAddress::getAllByName, tls);
  }

  private FetchPolicy fetchPolicy(CommandSpec spec) {
    Set<String> hosts;
    try {
      hosts = FetchPolicy.parseAllowedHosts(allowedHosts);
    } catch (IllegalArgumentException e) {
      throw usage(spec, "Invalid OFC_FETCH_ALLOWED_HOSTS: use comma-separated host names.");
    }
    if (maxBytes < 1) {
      throw usage(spec, "Invalid OFC_FETCH_MAX_BYTES: use a positive number of bytes.");
    }
    return new FetchPolicy(hosts, maxBytes, duration(spec, timeout, "OFC_FETCH_TIMEOUT"));
  }

  private static Duration duration(CommandSpec spec, String value, String variable) {
    try {
      return Durations.parse(value);
    } catch (IllegalArgumentException e) {
      throw usage(spec, "Invalid " + variable + ": " + e.getMessage() + ".");
    }
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static ParameterException usage(CommandSpec spec, String message) {
    return new ParameterException(spec.commandLine(), message);
  }
}
