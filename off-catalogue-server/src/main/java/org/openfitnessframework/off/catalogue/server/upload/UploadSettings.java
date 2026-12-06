package org.openfitnessframework.off.catalogue.server.upload;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.MediaTypes;

/**
 * The limits of {@code POST /v1/artifacts}: a size limit and a media-type allowlist per uploadable
 * artifact type, and the number of uploads that may run at once.
 *
 * @param maxBytes the size limit of each uploadable type, in bytes
 * @param mediaTypes the allowed {@code type/subtype} values of each uploadable type, lowercase
 * @param concurrency the most uploads in progress at once
 */
public record UploadSettings(
    Map<ArtifactType, Long> maxBytes, Map<ArtifactType, Set<String>> mediaTypes, int concurrency) {

  /** The six types this endpoint accepts, in the order of the documentation. */
  public static final List<ArtifactType> UPLOAD_TYPES =
      List.of(
          ArtifactType.EVIDENCE,
          ArtifactType.SCHEMA_BUNDLE,
          ArtifactType.CODELIST,
          ArtifactType.METHOD,
          ArtifactType.SCHEMA,
          ArtifactType.CONFIGURATION);

  /** Default number of uploads at once. */
  public static final int DEFAULT_CONCURRENCY = 4;

  /** Media types that are active content: refused for every type and in every allowlist. */
  public static final Set<String> ACTIVE_CONTENT =
      Set.of(
          "text/html",
          "application/xhtml+xml",
          "image/svg+xml",
          "text/javascript",
          "application/javascript",
          "application/ecmascript");

  private static final long MIB = 1024L * 1024;

  private static final Pattern TYPE_SUBTYPE =
      Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+/[!#$%&'*+.^_`|~0-9A-Za-z-]+");

  private static final Pattern WHOLE_NUMBER = Pattern.compile("[0-9]{1,18}");

  /** Validates and copies the settings. */
  public UploadSettings {
    maxBytes = Collections.unmodifiableMap(new EnumMap<>(maxBytes));
    Map<ArtifactType, Set<String>> copy = new EnumMap<>(ArtifactType.class);
    mediaTypes.forEach((type, list) -> copy.put(type, Set.copyOf(list)));
    mediaTypes = Collections.unmodifiableMap(copy);
    for (ArtifactType type : UPLOAD_TYPES) {
      Long limit = maxBytes.get(type);
      if (limit == null || limit < 1) {
        throw new IllegalArgumentException("No positive size limit for " + type.specName());
      }
      Set<String> allowed = mediaTypes.get(type);
      if (allowed == null || allowed.isEmpty()) {
        throw new IllegalArgumentException("No media types for " + type.specName());
      }
    }
    if (concurrency < 1) {
      throw new IllegalArgumentException("concurrency must be at least 1");
    }
  }

  /**
   * The default size limit of a type.
   *
   * @param type an uploadable type
   * @return bytes
   */
  public static long defaultMaxBytes(ArtifactType type) {
    return switch (type) {
      case EVIDENCE, CODELIST -> 16 * MIB;
      case SCHEMA_BUNDLE -> 64 * MIB;
      case METHOD, SCHEMA -> 4 * MIB;
      case CONFIGURATION -> MIB;
      case REPORT, PROFILE, DEFINITION ->
          throw new IllegalArgumentException("Not uploadable: " + type.specName());
    };
  }

  /**
   * The default allowlist of a type.
   *
   * @param type an uploadable type
   * @return the {@code type/subtype} values, in the documented order
   */
  public static List<String> defaultMediaTypes(ArtifactType type) {
    return switch (type) {
      case EVIDENCE ->
          List.of(
              "application/json",
              "application/ld+json",
              "application/geo+json",
              "text/csv",
              "text/plain",
              "application/xml",
              "application/pdf",
              "application/zip",
              "application/gzip",
              "image/png",
              "image/jpeg");
      case METHOD -> List.of("text/markdown", "text/plain", "application/pdf", "application/json");
      case SCHEMA ->
          List.of(
              "application/schema+json",
              "application/json",
              "application/xml",
              "text/turtle",
              "application/ld+json");
      case SCHEMA_BUNDLE -> List.of("application/zip", "application/gzip", "application/json");
      case CODELIST ->
          List.of(
              "application/json",
              "text/csv",
              "application/xml",
              "text/turtle",
              "application/ld+json");
      case CONFIGURATION -> List.of("application/json", "application/yaml", "text/plain");
      case REPORT, PROFILE, DEFINITION ->
          throw new IllegalArgumentException("Not uploadable: " + type.specName());
    };
  }

  /**
   * The settings with every default.
   *
   * @return the defaults
   */
  public static UploadSettings defaults() {
    Map<ArtifactType, Long> limits = new EnumMap<>(ArtifactType.class);
    Map<ArtifactType, Set<String>> lists = new EnumMap<>(ArtifactType.class);
    for (ArtifactType type : UPLOAD_TYPES) {
      limits.put(type, defaultMaxBytes(type));
      lists.put(type, Set.copyOf(defaultMediaTypes(type)));
    }
    return new UploadSettings(limits, lists, DEFAULT_CONCURRENCY);
  }

  /**
   * The suffix of a type in the setting names, e.g. {@code SCHEMA_BUNDLE}.
   *
   * @param type an uploadable type
   * @return the suffix
   */
  public static String settingSuffix(ArtifactType type) {
    return type.name();
  }

  /**
   * Parses a size limit: a positive whole number of bytes, digits only.
   *
   * @param value the setting
   * @return the limit
   * @throws IllegalArgumentException if it is not a positive whole number
   */
  public static long parseSize(String value) {
    String trimmed = value.strip();
    if (!WHOLE_NUMBER.matcher(trimmed).matches()) {
      throw new IllegalArgumentException("use a positive whole number of bytes");
    }
    long size = Long.parseLong(trimmed);
    if (size < 1) {
      throw new IllegalArgumentException("use a positive whole number of bytes");
    }
    return size;
  }

  /**
   * Parses an allowlist: comma-separated {@code type/subtype} entries without parameters; never
   * empty and never active content.
   *
   * @param value the setting
   * @return the entries, lowercase
   * @throws IllegalArgumentException if the list is empty or an entry is invalid
   */
  public static Set<String> parseMediaTypes(String value) {
    Set<String> entries = new LinkedHashSet<>();
    List<String> invalid = new ArrayList<>();
    for (String raw : value.split(",", -1)) {
      String entry = raw.strip();
      if (entry.isEmpty()) {
        continue;
      }
      if (!TYPE_SUBTYPE.matcher(entry).matches()) {
        invalid.add(entry);
        continue;
      }
      String lower = entry.toLowerCase(Locale.ROOT);
      if (ACTIVE_CONTENT.contains(lower)) {
        throw new IllegalArgumentException(lower + " is active content and is never accepted");
      }
      entries.add(lower);
    }
    if (!invalid.isEmpty()) {
      throw new IllegalArgumentException(
          "use type/subtype entries without parameters; invalid: " + String.join(", ", invalid));
    }
    if (entries.isEmpty()) {
      throw new IllegalArgumentException("the list must not be empty");
    }
    return entries;
  }

  /**
   * The {@code type/subtype} of a {@code Content-Type} value, lowercase.
   *
   * @param contentType the header value
   * @return the essence, or null if the value is not a valid media type
   */
  public static @Nullable String essence(String contentType) {
    if (!MediaTypes.isValid(contentType)) {
      return null;
    }
    int semicolon = contentType.indexOf(';');
    String essence = semicolon < 0 ? contentType : contentType.substring(0, semicolon);
    return essence.strip().toLowerCase(Locale.ROOT);
  }

  /**
   * The size limit of a type.
   *
   * @param type an uploadable type
   * @return bytes
   */
  public long maxBytes(ArtifactType type) {
    return Objects.requireNonNull(maxBytes.get(type), "not uploadable");
  }

  /**
   * Whether a media type essence is allowed for a type.
   *
   * @param type an uploadable type
   * @param essence a lowercase {@code type/subtype}
   * @return true if it is on the list (active content never is)
   */
  public boolean allows(ArtifactType type, String essence) {
    return !ACTIVE_CONTENT.contains(essence)
        && mediaTypes.getOrDefault(type, Set.of()).contains(essence);
  }

  /**
   * The largest size limit of all types.
   *
   * @return bytes
   */
  public long largestLimit() {
    return maxBytes.values().stream().mapToLong(Long::longValue).max().orElse(0);
  }
}
