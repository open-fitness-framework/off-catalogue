package org.openfitnessframework.off.catalogue.store.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreContract;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.Sha256;

class S3BlobStoreTest extends BlobStoreContract {

  private static final String SECRET = "test-only-secret";

  private FakeS3 s3;
  private S3BlobStore store;

  @BeforeEach
  void start() throws IOException {
    s3 = new FakeS3("ofc-test");
    store = new S3BlobStore(settings(s3.endpoint(), "ofc-test"));
  }

  @AfterEach
  void stop() {
    store.close();
    s3.close();
  }

  private static S3Settings settings(String endpoint, String bucket) {
    return new S3Settings(
        endpoint,
        "us-east-1",
        bucket,
        "ofc-test",
        SECRET,
        true,
        Duration.ofMillis(500),
        Duration.ofMillis(500));
  }

  @Override
  protected BlobStore store() {
    return store;
  }

  private Sha256 putSmall() throws IOException {
    Path file = randomFile(10);
    Sha256 digest = Sha256.of(Files.readAllBytes(file));
    store.put(digest, file, 10);
    return digest;
  }

  @Test
  void writesUnderTheDigestKey() throws IOException {
    Sha256 digest = putSmall();
    assertThat(s3.objects).containsKey("sha256/" + digest.hex());
    assertThat(store.kind()).isEqualTo("s3");
  }

  @Test
  void wrongCredentialsAreAConfigurationProblem() throws IOException {
    Sha256 digest = putSmall();
    s3.mode = FakeS3.Mode.ACCESS_DENIED;

    assertThatThrownBy(() -> store.open(digest))
        .isInstanceOfSatisfying(
            BlobStoreUnavailableException.class,
            e -> {
              assertThat(e.configurationProblem()).isTrue();
              assertThat(e).hasMessage("S3 error AccessDenied (HTTP 403)");
              assertThat(e.getMessage()).doesNotContain(SECRET);
            });
    assertThatThrownBy(() -> store.exists(digest))
        .isInstanceOf(BlobStoreUnavailableException.class);
    Path file = randomFile(5);
    assertThatThrownBy(() -> store.put(Sha256.of(Files.readAllBytes(file)), file, 5))
        .isInstanceOf(BlobStoreUnavailableException.class);
  }

  @Test
  void aMissingBucketIsAConfigurationProblem() throws IOException {
    Sha256 digest = Sha256.of(new byte[] {1});
    s3.mode = FakeS3.Mode.NO_SUCH_BUCKET;

    assertThatThrownBy(() -> store.open(digest))
        .isInstanceOfSatisfying(
            BlobStoreUnavailableException.class,
            e -> assertThat(e.configurationProblem()).isTrue());
    assertThatThrownBy(() -> store.exists(digest))
        .isInstanceOfSatisfying(
            BlobStoreUnavailableException.class,
            e -> assertThat(e).hasMessageContaining("NoSuchBucket"));
  }

  @Test
  void anotherBucketNameIsMissing() {
    try (S3BlobStore other = new S3BlobStore(settings(s3.endpoint(), "missing-bucket"))) {
      Sha256 digest = Sha256.of(new byte[] {2});
      assertThatThrownBy(() -> other.open(digest))
          .isInstanceOf(BlobStoreUnavailableException.class);
      assertThatThrownBy(() -> other.exists(digest))
          .isInstanceOf(BlobStoreUnavailableException.class);
    }
  }

  @Test
  void aServerErrorIsTransient() {
    s3.mode = FakeS3.Mode.SERVER_ERROR;
    assertThatThrownBy(() -> store.open(Sha256.of(new byte[] {3})))
        .isInstanceOfSatisfying(
            BlobStoreUnavailableException.class,
            e -> assertThat(e.configurationProblem()).isFalse());
    assertThatThrownBy(() -> store.exists(Sha256.of(new byte[] {3})))
        .isInstanceOf(BlobStoreUnavailableException.class);
  }

  @Test
  void noAnswerInTimeIsUnavailable() {
    s3.mode = FakeS3.Mode.SLOW;
    assertThatThrownBy(() -> store.open(Sha256.of(new byte[] {4})))
        .isInstanceOfSatisfying(
            BlobStoreUnavailableException.class,
            e -> assertThat(e).hasMessageStartingWith("S3 not reachable or no answer in time"));
  }

  @Test
  void anUnreachableStoreIsUnavailable() throws IOException {
    String endpoint = s3.endpoint();
    s3.close();
    try (S3BlobStore unreachable = new S3BlobStore(settings(endpoint, "ofc-test"))) {
      assertThatThrownBy(() -> unreachable.exists(Sha256.of(new byte[] {5})))
          .isInstanceOf(BlobStoreUnavailableException.class);
      Path file = randomFile(5);
      assertThatThrownBy(() -> unreachable.put(Sha256.of(Files.readAllBytes(file)), file, 5))
          .isInstanceOf(BlobStoreUnavailableException.class);
    }
  }

  @Test
  void aConcurrentPutConflictCountsAsExisting() throws IOException {
    s3.mode = FakeS3.Mode.PUT_CONFLICT;
    Path file = randomFile(10);
    Sha256 digest = Sha256.of(Files.readAllBytes(file));
    assertThat(store.put(digest, file, 10)).isEqualTo(BlobStore.PutOutcome.ALREADY_EXISTS);
  }

  @Test
  void readsByteByByte() throws IOException {
    Sha256 digest = putSmall();
    try (InputStream in = store.open(digest)) {
      int count = 0;
      while (in.read() >= 0) {
        count++;
      }
      assertThat(count).isEqualTo(10);
    }
  }

  @Test
  void settingsNeverPrintTheSecret() {
    S3Settings settings = settings("http://s3:9000", "b");
    assertThat(settings.toString()).doesNotContain(SECRET).contains("bucket=b");
    assertThatThrownBy(() ->
            new S3Settings(null, "us-east-1", " ", "id", "s", true, Duration.ZERO, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void closingTwiceIsHarmless() {
    store.close();
    store.close();
  }

  @Test
  void accessCheckPassesWithoutStoringTheProbe() {
    store.checkAccess();

    assertThat(s3.objects).isEmpty();
  }

  @Test
  void accessCheckFailsWithWrongCredentialsOrWithoutTheBucket() {
    s3.mode = FakeS3.Mode.ACCESS_DENIED;
    assertThatThrownBy(store::checkAccess)
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessage("S3 error AccessDenied (HTTP 403)")
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(SECRET));

    s3.mode = FakeS3.Mode.NO_SUCH_BUCKET;
    assertThatThrownBy(store::checkAccess)
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessage("S3 error NoSuchBucket (HTTP 404)");

    s3.mode = FakeS3.Mode.SERVER_ERROR;
    assertThatThrownBy(store::checkAccess).isInstanceOf(BlobStoreUnavailableException.class);
  }

  @Test
  void accessCheckFailsWhenTheStoreIsUnreachable() {
    try (S3BlobStore unreachable = new S3BlobStore(settings("http://127.0.0.1:1", "ofc-test"))) {
      assertThatThrownBy(unreachable::checkAccess)
          .isInstanceOf(BlobStoreUnavailableException.class)
          .hasMessageStartingWith("S3 not reachable");
    }
  }

  @Test
  void accessCheckFailsWhenTheStoreIgnoresTheConditions() {
    s3.mode = FakeS3.Mode.IGNORE_CONDITIONS;

    assertThatThrownBy(store::checkAccess)
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessageContaining("stored the health probe");
  }

  @Test
  void onlyRefusalsAfterTheAccessCheckCountAsWritable() {
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(400, "BadDigest"))).isTrue();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(412, "PreconditionFailed"))).isTrue();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(404, "NoSuchKey"))).isTrue();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(404, "NoSuchBucket"))).isFalse();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(400, "InvalidRequest"))).isFalse();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(403, "AccessDenied"))).isFalse();
    assertThat(S3BlobStore.refusedAfterAccessCheck(s3Error(500, "InternalError"))).isFalse();
  }

  private static software.amazon.awssdk.awscore.exception.AwsServiceException s3Error(
      int status, String code) {
    return software.amazon.awssdk.services.s3.model.S3Exception.builder()
        .statusCode(status)
        .awsErrorDetails(
            software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                .errorCode(code)
                .build())
        .build();
  }

  @Test
  void deletesEveryVersionAndDeleteMarkerOfTheKeyWithGovernanceBypass() throws IOException {
    Sha256 digest = putSmall();
    String key = "sha256/" + digest.hex();
    // An older version, a delete marker and a neighbour key that shares the prefix
    s3.addVersion(key, new byte[] {1});
    s3.versions.getOrDefault(key, new ArrayList<>()).add("m-old");
    s3.addVersion(key + "-other", new byte[] {2});
    store.delete(digest);
    assertThat(s3.versions.get(key)).isEmpty();
    assertThat(s3.objects).doesNotContainKey(key).containsKey(key + "-other");
    assertThat(s3.bypassed).hasSize(3);
    // Nothing left: no request adds a delete marker
    store.delete(digest);
    assertThat(s3.versions.get(key)).isEmpty();
  }

  @Test
  void aStoreWithoutVersionListingDeletesTheObject() throws IOException {
    Sha256 digest = putSmall();
    s3.mode = FakeS3.Mode.NO_VERSIONING;
    store.delete(digest);
    assertThat(s3.objects).doesNotContainKey("sha256/" + digest.hex());
  }

  @Test
  void versionsThatStayAreReportedAsUnavailable() throws IOException {
    Sha256 digest = putSmall();
    s3.mode = FakeS3.Mode.KEEP_VERSIONS;
    assertThatThrownBy(() -> store.delete(digest))
        .isInstanceOf(BlobStoreUnavailableException.class)
        .hasMessageContaining("still lists versions");
  }

  @Test
  void aRefusedDeletionIsUnavailable() throws IOException {
    Sha256 digest = putSmall();
    s3.mode = FakeS3.Mode.ACCESS_DENIED;
    assertThatThrownBy(() -> store.delete(digest))
        .isInstanceOf(BlobStoreUnavailableException.class);
  }
}
