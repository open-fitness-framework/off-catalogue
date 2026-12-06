package org.openfitnessframework.off.catalogue.server.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.s3.S3BlobStore;
import org.openfitnessframework.off.catalogue.store.s3.S3Settings;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;

/** Blob store options of {@code ofc serve}; each also has an {@code OFC_…} variable. */
final class BlobStoreOptions {

  @Option(
      names = "--blob-store",
      paramLabel = "<s3|file>",
      defaultValue = "${env:OFC_BLOB_STORE}",
      description = "Blob store type: s3 or file (env OFC_BLOB_STORE).")
  @Nullable String type;

  @Option(
      names = "--blob-dir",
      paramLabel = "<dir>",
      defaultValue = "${env:OFC_BLOB_DIR}",
      description = "Directory of the file blob store (env OFC_BLOB_DIR).")
  @Nullable Path dir;

  @Option(
      names = "--s3-endpoint",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_S3_ENDPOINT}",
      description = "S3 endpoint URL; empty for AWS (env OFC_S3_ENDPOINT).")
  @Nullable String endpoint;

  @Option(
      names = "--s3-region",
      paramLabel = "<region>",
      defaultValue = "${env:OFC_S3_REGION:-us-east-1}",
      description = "S3 region (env OFC_S3_REGION, default us-east-1).")
  String region = "us-east-1";

  @Option(
      names = "--s3-bucket",
      paramLabel = "<bucket>",
      defaultValue = "${env:OFC_S3_BUCKET}",
      description = "S3 bucket (env OFC_S3_BUCKET).")
  @Nullable String bucket;

  @Option(
      names = "--s3-access-key-id",
      paramLabel = "<id>",
      defaultValue = "${env:OFC_S3_ACCESS_KEY_ID}",
      description = "S3 access key id (env OFC_S3_ACCESS_KEY_ID).")
  @Nullable String accessKeyId;

  @Option(
      names = "--s3-secret-access-key-file",
      paramLabel = "<file>",
      defaultValue = "${env:OFC_S3_SECRET_ACCESS_KEY_FILE}",
      description = "File with the S3 secret access key (env OFC_S3_SECRET_ACCESS_KEY_FILE).")
  @Nullable Path secretAccessKeyFile;

  @Option(
      names = "--s3-path-style",
      arity = "1",
      paramLabel = "<true|false>",
      defaultValue = "${env:OFC_S3_PATH_STYLE:-false}",
      description = "Path-style S3 access, e.g. for MinIO (env OFC_S3_PATH_STYLE, default false).")
  boolean pathStyle;

  /**
   * Creates the configured blob store. The S3 client is created on first use, so nothing here
   * connects to the network.
   *
   * @param spec the command, for usage errors
   * @return the blob store
   * @throws ParameterException (exit code 2) if the configuration is incomplete or invalid
   */
  BlobStore create(CommandSpec spec) {
    String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
    switch (kind) {
      case "file" -> {
        Path directory = dir;
        if (directory == null) {
          throw usage(spec, "Missing blob directory: set OFC_BLOB_DIR or --blob-dir.");
        }
        try {
          return new FileBlobStore(directory);
        } catch (UncheckedIOException e) {
          throw usage(spec, "Cannot create the blob directory " + directory + ".");
        }
      }
      case "s3" -> {
        return new S3BlobStore(s3Settings(spec));
      }
      case "" -> throw usage(spec, "Missing blob store: set OFC_BLOB_STORE (s3 or file).");
      default -> throw usage(spec, "Unknown blob store '" + type + "': use s3 or file.");
    }
  }

  private S3Settings s3Settings(CommandSpec spec) {
    String bucketName = required(spec, bucket, "OFC_S3_BUCKET", "--s3-bucket");
    String keyId = required(spec, accessKeyId, "OFC_S3_ACCESS_KEY_ID", "--s3-access-key-id");
    Path secretFile = secretAccessKeyFile;
    if (secretFile == null) {
      throw usage(
          spec,
          "Missing S3 secret: set OFC_S3_SECRET_ACCESS_KEY_FILE or --s3-secret-access-key-file.");
    }
    String secret;
    try {
      secret = DatabaseOptions.stripLineEnd(Files.readString(secretFile, StandardCharsets.UTF_8));
    } catch (IOException e) {
      // The path only, never the content
      throw usage(spec, "Cannot read the S3 secret access key file " + secretFile + ".");
    }
    String url = endpoint == null || endpoint.isBlank() ? null : endpoint.trim();
    if (url != null && !(url.startsWith("http://") || url.startsWith("https://"))) {
      throw usage(spec, "Invalid S3 endpoint: use an http or https URL.");
    }
    try {
      return new S3Settings(
          url,
          region,
          bucketName,
          keyId,
          secret,
          pathStyle,
          S3Settings.DEFAULT_CONNECT_TIMEOUT,
          S3Settings.DEFAULT_READ_TIMEOUT);
    } catch (IllegalArgumentException e) {
      throw usage(spec, "Invalid S3 settings: " + e.getMessage());
    }
  }

  private static String required(
      CommandSpec spec, @Nullable String value, String variable, String option) {
    if (value == null || value.isBlank()) {
      throw usage(spec, "Missing " + variable + " (or " + option + ") for the s3 blob store.");
    }
    return value.trim();
  }

  private static ParameterException usage(CommandSpec spec, String message) {
    return new ParameterException(spec.commandLine(), message);
  }
}
