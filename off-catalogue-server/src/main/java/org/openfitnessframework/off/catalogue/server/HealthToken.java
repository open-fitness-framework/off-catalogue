package org.openfitnessframework.off.catalogue.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The token that opens {@code /health}: read once from the file named by {@code HEALTH_TOKEN_FILE},
 * never from an environment variable. Without a usable file every request is refused. The token is
 * never logged; it is compared in constant time.
 */
public final class HealthToken {

  private static final Logger LOG = LoggerFactory.getLogger(HealthToken.class);

  private static final String BEARER = "bearer ";

  private final byte @Nullable [] digest;

  private HealthToken(byte @Nullable [] digest) {
    this.digest = digest;
  }

  /**
   * A token that refuses every request.
   *
   * @return the token
   */
  public static HealthToken none() {
    return new HealthToken(null);
  }

  /**
   * A token with a known value, for tests.
   *
   * @param token the value
   * @return the token
   */
  public static HealthToken of(String token) {
    if (token.isEmpty()) {
      throw new IllegalArgumentException("The health token must not be empty.");
    }
    return new HealthToken(sha256(token));
  }

  /**
   * Loads the token at start. Problems are logged and leave {@code /health} closed; the OFC still
   * starts.
   *
   * @param file the value of {@code HEALTH_TOKEN_FILE}, or null if not set
   * @param environmentToken the value of {@code HEALTH_TOKEN}, or null if not set; refused
   * @return the token
   */
  public static HealthToken load(@Nullable Path file, @Nullable String environmentToken) {
    if (environmentToken != null) {
      LOG.atError()
          .setMessage("health.token_env_refused")
          .addKeyValue(
              "cause", "HEALTH_TOKEN is ignored: put the token in a file and set HEALTH_TOKEN_FILE")
          .log();
    }
    if (file == null) {
      LOG.atWarn()
          .setMessage("health.token_not_configured")
          .addKeyValue("cause", "HEALTH_TOKEN_FILE is not set: /health is closed")
          .log();
      return none();
    }
    String token;
    try {
      token = stripLineEnd(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException | RuntimeException e) {
      // The path only, never the content
      LOG.atWarn()
          .setMessage("health.token_unreadable")
          .addKeyValue("file", file.toString())
          .addKeyValue("error", e.getClass().getName())
          .log();
      return none();
    }
    if (token.isBlank()) {
      LOG.atWarn()
          .setMessage("health.token_unreadable")
          .addKeyValue("file", file.toString())
          .addKeyValue("cause", "empty")
          .log();
      return none();
    }
    LOG.atInfo().setMessage("health.token_loaded").log();
    return new HealthToken(sha256(token));
  }

  /**
   * Whether a token is configured.
   *
   * @return false if every request is refused
   */
  public boolean configured() {
    return digest != null;
  }

  /**
   * Checks an {@code Authorization} header.
   *
   * @param authorization the header value, or null if absent
   * @return true only for {@code Bearer <token>} with the configured token
   */
  public boolean accepts(@Nullable String authorization) {
    byte[] expected = digest;
    if (expected == null || authorization == null) {
      return false;
    }
    if (authorization.length() <= BEARER.length()
        || !authorization.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      return false;
    }
    // Digests of equal length: the comparison takes the same time for every wrong token
    return MessageDigest.isEqual(expected, sha256(authorization.substring(BEARER.length())));
  }

  private static String stripLineEnd(String value) {
    String result = value;
    while (result.endsWith("\n") || result.endsWith("\r")) {
      result = result.substring(0, result.length() - 1);
    }
    return result;
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  @Override
  public String toString() {
    return configured() ? "HealthToken[configured]" : "HealthToken[none]";
  }
}
