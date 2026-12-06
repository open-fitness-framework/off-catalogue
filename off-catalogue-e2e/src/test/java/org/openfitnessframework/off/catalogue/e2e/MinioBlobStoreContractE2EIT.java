package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreContract;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.s3.S3BlobStore;
import org.openfitnessframework.off.catalogue.store.s3.S3Settings;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse;
import software.amazon.awssdk.services.s3.model.ObjectLockEnabled;
import software.amazon.awssdk.services.s3.model.ObjectLockRetentionMode;

/**
 * PROJ-4 AC-30: the blob store contract against MinIO of the test environment. PROJ-3 AC-7: the
 * storage check passes on a bucket with object lock without leaving an object or a version, and
 * fails with wrong credentials.
 */
class MinioBlobStoreContractE2EIT extends BlobStoreContract {

  @Override
  protected BlobStore store() {
    return TestEnvironment.blobStore();
  }

  private static S3Client client() {
    S3Settings settings = TestEnvironment.s3Settings();
    return S3Client.builder()
        .region(Region.of(settings.region()))
        .endpointOverride(URI.create(Objects.requireNonNull(settings.endpoint())))
        .forcePathStyle(true)
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey())))
        .httpClient(UrlConnectionHttpClient.create())
        .build();
  }

  private static S3Settings withBucket(String bucket, String secret) {
    S3Settings base = TestEnvironment.s3Settings();
    return new S3Settings(
        base.endpoint(),
        base.region(),
        bucket,
        base.accessKeyId(),
        secret,
        true,
        Duration.ofSeconds(5),
        Duration.ofSeconds(10));
  }

  @Test
  void storageCheckLeavesNothingInABucketWithObjectLock() {
    String bucket = "ofc-lock-" + UUID.randomUUID().toString().substring(0, 8);
    try (S3Client client = client()) {
      client.createBucket(b -> b.bucket(bucket).objectLockEnabledForBucket(true));
      try {
        client.putObjectLockConfiguration(b ->
            b.bucket(bucket)
                .objectLockConfiguration(c ->
                    c.objectLockEnabled(ObjectLockEnabled.ENABLED)
                        .rule(r ->
                            r.defaultRetention(
                                d -> d.mode(ObjectLockRetentionMode.GOVERNANCE).days(1)))));
        try (S3BlobStore store =
            new S3BlobStore(withBucket(bucket, TestEnvironment.s3Settings().secretAccessKey()))) {
          store.checkAccess();
          store.checkAccess();
        }
        ListObjectVersionsResponse versions = client.listObjectVersions(b -> b.bucket(bucket));
        assertThat(versions.versions()).isEmpty();
        assertThat(versions.deleteMarkers()).isEmpty();
      } finally {
        client.deleteBucket(b -> b.bucket(bucket));
      }
    }
  }

  @Test
  void storageCheckFailsWithWrongCredentialsOrAMissingBucket() {
    String bucket = TestEnvironment.s3Settings().bucket();
    try (S3BlobStore wrongSecret =
        new S3BlobStore(withBucket(bucket, "wrong-" + UUID.randomUUID()))) {
      assertThatThrownBy(wrongSecret::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessageStartingWith("S3 error ");
    }
    try (S3BlobStore missing =
        new S3BlobStore(
            withBucket(
                "ofc-missing-" + UUID.randomUUID().toString().substring(0, 8),
                TestEnvironment.s3Settings().secretAccessKey()))) {
      assertThatThrownBy(missing::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessageContaining("NoSuchBucket");
    }
    try (S3Client client = client()) {
      // Nothing written to the test bucket under the probe key
      assertThat(
              client
                  .listObjectVersions(b -> b.bucket(bucket).prefix("sha256/" + "0".repeat(64)))
                  .versions())
          .isEmpty();
    }
  }
}
