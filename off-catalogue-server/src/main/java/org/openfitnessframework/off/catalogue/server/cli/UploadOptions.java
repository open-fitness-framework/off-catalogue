package org.openfitnessframework.off.catalogue.server.cli;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;

/**
 * Upload options of {@code ofc serve} (PROJ-16): a size limit and a media-type allowlist per
 * uploadable artifact type and the number of uploads at once; each also has an {@code OFC_…}
 * variable. Invalid values end the start with exit code 2 and the name of the setting.
 */
final class UploadOptions {

  @Option(
      names = "--upload-max-bytes-evidence",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_EVIDENCE:-16777216}",
      description =
          "Size limit of a evidence upload in bytes (env OFC_UPLOAD_MAX_BYTES_EVIDENCE, default 16777216).")
  String evidenceMaxBytes = "16777216";

  @Option(
      names = "--upload-media-types-evidence",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_EVIDENCE:-application/json,application/ld+json,application/geo+json,text/csv,text/plain,application/xml,application/pdf,application/zip,application/gzip,image/png,image/jpeg}",
      description =
          "Comma-separated type/subtype values accepted for evidence uploads (env OFC_UPLOAD_MEDIA_TYPES_EVIDENCE).")
  String evidenceMediaTypes =
      "application/json,application/ld+json,application/geo+json,text/csv,text/plain,application/xml,application/pdf,application/zip,application/gzip,image/png,image/jpeg";

  @Option(
      names = "--upload-max-bytes-schema-bundle",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_SCHEMA_BUNDLE:-67108864}",
      description =
          "Size limit of a schema-bundle upload in bytes (env OFC_UPLOAD_MAX_BYTES_SCHEMA_BUNDLE, default 67108864).")
  String schemaBundleMaxBytes = "67108864";

  @Option(
      names = "--upload-media-types-schema-bundle",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_SCHEMA_BUNDLE:-application/zip,application/gzip,application/json}",
      description =
          "Comma-separated type/subtype values accepted for schema-bundle uploads (env OFC_UPLOAD_MEDIA_TYPES_SCHEMA_BUNDLE).")
  String schemaBundleMediaTypes = "application/zip,application/gzip,application/json";

  @Option(
      names = "--upload-max-bytes-codelist",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_CODELIST:-16777216}",
      description =
          "Size limit of a codelist upload in bytes (env OFC_UPLOAD_MAX_BYTES_CODELIST, default 16777216).")
  String codelistMaxBytes = "16777216";

  @Option(
      names = "--upload-media-types-codelist",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_CODELIST:-application/json,text/csv,application/xml,text/turtle,application/ld+json}",
      description =
          "Comma-separated type/subtype values accepted for codelist uploads (env OFC_UPLOAD_MEDIA_TYPES_CODELIST).")
  String codelistMediaTypes =
      "application/json,text/csv,application/xml,text/turtle,application/ld+json";

  @Option(
      names = "--upload-max-bytes-method",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_METHOD:-4194304}",
      description =
          "Size limit of a method upload in bytes (env OFC_UPLOAD_MAX_BYTES_METHOD, default 4194304).")
  String methodMaxBytes = "4194304";

  @Option(
      names = "--upload-media-types-method",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_METHOD:-text/markdown,text/plain,application/pdf,application/json}",
      description =
          "Comma-separated type/subtype values accepted for method uploads (env OFC_UPLOAD_MEDIA_TYPES_METHOD).")
  String methodMediaTypes = "text/markdown,text/plain,application/pdf,application/json";

  @Option(
      names = "--upload-max-bytes-schema",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_SCHEMA:-4194304}",
      description =
          "Size limit of a schema upload in bytes (env OFC_UPLOAD_MAX_BYTES_SCHEMA, default 4194304).")
  String schemaMaxBytes = "4194304";

  @Option(
      names = "--upload-media-types-schema",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_SCHEMA:-application/schema+json,application/json,application/xml,text/turtle,application/ld+json}",
      description =
          "Comma-separated type/subtype values accepted for schema uploads (env OFC_UPLOAD_MEDIA_TYPES_SCHEMA).")
  String schemaMediaTypes =
      "application/schema+json,application/json,application/xml,text/turtle,application/ld+json";

  @Option(
      names = "--upload-max-bytes-configuration",
      paramLabel = "<bytes>",
      defaultValue = "${env:OFC_UPLOAD_MAX_BYTES_CONFIGURATION:-1048576}",
      description =
          "Size limit of a configuration upload in bytes (env OFC_UPLOAD_MAX_BYTES_CONFIGURATION, default 1048576).")
  String configurationMaxBytes = "1048576";

  @Option(
      names = "--upload-media-types-configuration",
      paramLabel = "<types>",
      defaultValue =
          "${env:OFC_UPLOAD_MEDIA_TYPES_CONFIGURATION:-application/json,application/yaml,text/plain}",
      description =
          "Comma-separated type/subtype values accepted for configuration uploads (env OFC_UPLOAD_MEDIA_TYPES_CONFIGURATION).")
  String configurationMediaTypes = "application/json,application/yaml,text/plain";

  @Option(
      names = "--upload-concurrency",
      paramLabel = "<n>",
      defaultValue = "${env:OFC_UPLOAD_CONCURRENCY:-4}",
      description = "Most uploads in progress at once (env OFC_UPLOAD_CONCURRENCY, default 4).")
  String concurrency = "4";

  /**
   * Builds the settings from the options.
   *
   * @param spec the command, for usage errors
   * @return the settings
   * @throws ParameterException (exit code 2) naming the invalid setting
   */
  UploadSettings settings(CommandSpec spec) {
    Map<ArtifactType, Long> limits = new EnumMap<>(ArtifactType.class);
    Map<ArtifactType, Set<String>> lists = new EnumMap<>(ArtifactType.class);
    put(spec, limits, lists, ArtifactType.EVIDENCE, evidenceMaxBytes, evidenceMediaTypes);
    put(
        spec,
        limits,
        lists,
        ArtifactType.SCHEMA_BUNDLE,
        schemaBundleMaxBytes,
        schemaBundleMediaTypes);
    put(spec, limits, lists, ArtifactType.CODELIST, codelistMaxBytes, codelistMediaTypes);
    put(spec, limits, lists, ArtifactType.METHOD, methodMaxBytes, methodMediaTypes);
    put(spec, limits, lists, ArtifactType.SCHEMA, schemaMaxBytes, schemaMediaTypes);
    put(
        spec,
        limits,
        lists,
        ArtifactType.CONFIGURATION,
        configurationMaxBytes,
        configurationMediaTypes);
    int slots;
    try {
      long parsed = UploadSettings.parseSize(concurrency);
      if (parsed > 1024) {
        throw new IllegalArgumentException("too large");
      }
      slots = (int) parsed;
    } catch (IllegalArgumentException e) {
      throw new ParameterException(
          spec.commandLine(), "Invalid OFC_UPLOAD_CONCURRENCY: use a whole number from 1 to 1024.");
    }
    return new UploadSettings(limits, lists, slots);
  }

  private static void put(
      CommandSpec spec,
      Map<ArtifactType, Long> limits,
      Map<ArtifactType, Set<String>> lists,
      ArtifactType type,
      String maxBytes,
      String mediaTypes) {
    String suffix = UploadSettings.settingSuffix(type);
    try {
      limits.put(type, UploadSettings.parseSize(maxBytes));
    } catch (IllegalArgumentException e) {
      throw new ParameterException(
          spec.commandLine(),
          "Invalid OFC_UPLOAD_MAX_BYTES_" + suffix + ": " + e.getMessage() + ".");
    }
    try {
      lists.put(type, UploadSettings.parseMediaTypes(mediaTypes));
    } catch (IllegalArgumentException e) {
      throw new ParameterException(
          spec.commandLine(),
          "Invalid OFC_UPLOAD_MEDIA_TYPES_" + suffix + ": " + e.getMessage() + ".");
    }
  }
}
