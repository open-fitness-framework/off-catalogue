package org.openfitnessframework.off.catalogue.store.s3;

import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Settings of the S3 blob store. {@link #toString()} never prints the secret key.
 *
 * @param endpoint endpoint URL, e.g. {@code http://s3:9000}; null for the AWS default endpoint
 * @param region the region, e.g. {@code us-east-1}
 * @param bucket the bucket
 * @param accessKeyId the access key id
 * @param secretAccessKey the secret access key (read from a file by the caller)
 * @param pathStyle true for path-style access (MinIO and most S3-compatible stores)
 * @param connectTimeout time limit to connect
 * @param readTimeout time limit for each read on the connection
 */
public record S3Settings(
    @Nullable String endpoint,
    String region,
    String bucket,
    String accessKeyId,
    String secretAccessKey,
    boolean pathStyle,
    Duration connectTimeout,
    Duration readTimeout) {

  /** Time limit to connect, unless configured otherwise. */
  public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);

  /** Time limit for each read, unless configured otherwise. */
  public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);

  /** Checks the required values. */
  public S3Settings {
    Objects.requireNonNull(region, "region");
    Objects.requireNonNull(bucket, "bucket");
    Objects.requireNonNull(accessKeyId, "accessKeyId");
    Objects.requireNonNull(secretAccessKey, "secretAccessKey");
    if (bucket.isBlank() || region.isBlank() || accessKeyId.isBlank()) {
      throw new IllegalArgumentException("Bucket, region and access key id must not be empty.");
    }
  }

  @Override
  public String toString() {
    return "S3Settings[endpoint="
        + endpoint
        + ", region="
        + region
        + ", bucket="
        + bucket
        + ", pathStyle="
        + pathStyle
        + "]";
  }
}
