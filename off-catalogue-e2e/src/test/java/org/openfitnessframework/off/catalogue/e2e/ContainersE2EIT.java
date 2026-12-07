package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.StoreResult;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ObjectLockEnabled;
import software.amazon.awssdk.services.s3.model.ObjectLockRetentionMode;

/**
 * Tests that control the containers of the test environment: memory under four parallel 256 MiB
 * downloads (PROJ-4 AC-28) and four parallel 64 MiB uploads (PROJ-16 AC-19), the OFC without
 * PostgreSQL (PROJ-3 AC-12) and without MinIO (PROJ-4 AC-29, PROJ-3 AC-12). They run last, because
 * they stop PostgreSQL and MinIO. They are skipped only outside the pipeline's compose environment
 * ({@code SERVICES} not set).
 */
@Order(Integer.MAX_VALUE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ContainersE2EIT {

  private static final Publisher PUBLISHER = new Publisher("test-publisher", null);

  private static final long SIZE = 256L * 1024 * 1024;

  @TempDir static Path temp;

  @BeforeAll
  static void onlyInTheComposeEnvironment() {
    assumeTrue(
        TestEnvironment.composeEnvironment(),
        "SERVICES is not set: no compose test environment to control");
  }

  private static String state(String container) throws IOException, InterruptedException {
    return Docker.inspect(
        container,
        "{{.State.Running}} {{.State.OOMKilled}} {{.RestartCount}} {{.State.StartedAt}}");
  }

  @Test
  @Order(1)
  void fourParallel256MiBDownloadsStayInsideTheMemoryLimit() throws Exception {
    String ofc = Docker.container("ofc");
    assertThat(Docker.inspect(ofc, "{{.HostConfig.Memory}}")).isEqualTo(String.valueOf(512L << 20));
    String before = state(ofc);
    assertThat(before).startsWith("true false 0 ");

    // 256 MiB of pseudo-random bytes, unique per run, seeded directly into MinIO
    Path file = temp.resolve("evidence.bin");
    Random random = new Random(UUID.randomUUID().getMostSignificantBits());
    byte[] chunk = new byte[1 << 20];
    try (var out = Files.newOutputStream(file)) {
      for (long written = 0; written < SIZE; written += chunk.length) {
        random.nextBytes(chunk);
        out.write(chunk);
      }
    }
    StoreResult stored;
    try (InputStream in = Files.newInputStream(file)) {
      stored =
          TestEnvironment.store()
              .store(
                  PUBLISHER,
                  new StoreRequest("evidence", "application/octet-stream", null, null),
                  in);
    }
    Files.delete(file);
    Sha256 digest = stored.digest();
    assertThat(TestEnvironment.blobStore().exists(digest)).isTrue();

    String path = "/artifacts/sha256/" + digest.hex();
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Future<String>> downloads = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        downloads.add(pool.submit(() -> download(path)));
      }
      for (Future<String> download : downloads) {
        assertThat(download.get()).isEqualTo(SIZE + " " + digest.hex());
      }
    } finally {
      pool.shutdown();
    }

    // Still the same, running container: not killed for lack of memory, not restarted
    Thread.sleep(2_000);
    assertThat(state(ofc)).isEqualTo(before);
  }

  @Test
  @Order(2)
  void fourParallel64MiBUploadsStayInsideTheMemoryLimit() throws Exception {
    String ofc = Docker.container("ofc");
    String before = state(ofc);
    assertThat(before).startsWith("true false 0 ");

    // PROJ-16 AC-19: four 64 MiB schema bundles with different bytes at the same time
    UploadE2EIT.uploadFourParallelBundles(temp);

    // Still the same, running container: not killed for lack of memory, not restarted
    Thread.sleep(2_000);
    assertThat(state(ofc)).isEqualTo(before);
  }

  private static String download(String path) throws IOException, InterruptedException {
    HttpResponse<InputStream> response =
        Api.CLIENT.send(
            HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + path))
                .timeout(Duration.ofMinutes(5))
                .build(),
            HttpResponse.BodyHandlers.ofInputStream());
    assertThat(response.statusCode()).isEqualTo(200);
    MessageDigest md = Sha256.newMessageDigest();
    long size = 0;
    try (InputStream in = response.body()) {
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        md.update(buffer, 0, n);
        size += n;
      }
    }
    return size + " " + Sha256.ofBytes(md.digest()).hex();
  }

  @Test
  @Order(3)
  void readyzFailsWhilePostgresIsStoppedAndLivezStaysUp() throws Exception {
    String db = Docker.container("db");
    String ofc = Docker.container("ofc");
    String before = state(ofc);
    waitForReadyz(200);
    Docker.run("stop", db);
    try {
      waitForReadyz(503);
      HttpResponse<byte[]> readyz = Api.get("/readyz");
      assertThat(new String(readyz.body(), StandardCharsets.UTF_8))
          .isEqualTo("{\"status\":\"down\"}");
      assertThat(Api.get("/livez").statusCode()).isEqualTo(200);

      HttpResponse<byte[]> health = HealthE2EIT.health();
      assertThat(health.statusCode()).isEqualTo(503);
      String body = HealthE2EIT.body(health);
      assertThat(body)
          .startsWith("{\"status\":\"down\"")
          .contains("\"db\":{\"status\":\"down\",\"critical\":true,\"error\":")
          .contains("\"storage\":{\"status\":\"up\"")
          .doesNotContain("test-only-db-password");
    } finally {
      Docker.run("start", db);
    }
    waitForReadyz(200);
    // The same container, not restarted
    assertThat(state(ofc)).isEqualTo(before);
    String logs = Docker.run("logs", "--since", "5m", ofc);
    assertThat(logs)
        .contains("health.component_down")
        .doesNotContain("test-only-db-password")
        .doesNotContain(TestEnvironment.healthToken());
  }

  private static void waitForReadyz(int status) throws InterruptedException {
    int last = -1;
    for (int i = 0; i < 60; i++) {
      try {
        last = Api.get("/readyz").statusCode();
        if (last == status) {
          return;
        }
      } catch (IOException e) {
        // not listening yet
      }
      Thread.sleep(1_000);
    }
    throw new AssertionError("/readyz did not answer " + status + " (last " + last + ")");
  }

  @Test
  @Order(4)
  void servesWhatItCanWhileMinioIsStopped() throws Exception {
    String run = UUID.randomUUID().toString();
    String id = "https://example.org/e2e/" + run + "/minio-down";
    // One artifact type per id (PROJ-5, AC-18)
    Sha256 report = seed("report", id + "/r", "report " + run, "application/json");
    Sha256 profile = seed("profile", id + "/p", "profile " + run, "application/json");
    Sha256 definition = seed("definition", id + "/d", "definition " + run, "application/json");
    Sha256 method = seed("method", id, "method " + run, "text/plain");
    Sha256 evidence = seed("evidence", id, "evidence " + run, "text/plain");

    String s3 = Docker.container("s3");
    String ofc = Docker.container("ofc");
    Docker.run("stop", s3);
    try {
      Docker.run("restart", ofc);
      checkWhileMinioIsStopped(ofc, id, report, profile, definition, method, evidence);
    } finally {
      restartMinio(s3);
    }
    // PROJ-3: ready again once MinIO and the bucket are back
    waitForReadyz(200);
  }

  private static void checkWhileMinioIsStopped(
      String ofc,
      String id,
      Sha256 report,
      Sha256 profile,
      Sha256 definition,
      Sha256 method,
      Sha256 evidence)
      throws Exception {
    waitForLivez();
    // Stays up
    Thread.sleep(5_000);
    assertThat(Docker.inspect(ofc, "{{.State.Running}}")).isEqualTo("true");
    assertThat(Api.get("/livez").statusCode()).isEqualTo(200);
    // PROJ-3 AC-12: not ready without the blob store, without details
    HttpResponse<byte[]> readyz = Api.get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertThat(new String(readyz.body(), StandardCharsets.UTF_8))
        .isEqualTo("{\"status\":\"down\"}");
    HttpResponse<byte[]> health = HealthE2EIT.health();
    assertThat(health.statusCode()).isEqualTo(503);
    assertThat(HealthE2EIT.body(health))
        .contains("\"storage\":{\"status\":\"down\",\"critical\":true,\"error\":")
        .contains("\"db\":{\"status\":\"up\"")
        .doesNotContain("test-only-minio-password");

    for (Sha256 db : List.of(report, profile, definition)) {
      assertThat(Api.get("/artifacts/sha256/" + db.hex()).statusCode()).isEqualTo(200);
    }
    assertThat(Api.get("/v1/artifacts/sha256/" + method.hex()).statusCode()).isEqualTo(200);
    assertThat(Api.get("/v1/artifacts/sha256/" + evidence.hex()).statusCode()).isEqualTo(200);
    String q = java.net.URLEncoder.encode(id, StandardCharsets.UTF_8);
    assertThat(Api.get("/v1/artifacts/resolve?id=" + q + "&digest=" + method.hex()).statusCode())
        .isEqualTo(308);
    HttpResponse<byte[]> versions = Api.get("/v1/artifacts?id=" + q);
    assertThat(versions.statusCode()).isEqualTo(200);
    assertThat(new String(versions.body(), StandardCharsets.UTF_8)).contains(method.hex());
    HttpResponse<byte[]> profiles =
        Api.get(
            "/v1/artifacts?id=" + java.net.URLEncoder.encode(id + "/p", StandardCharsets.UTF_8));
    assertThat(new String(profiles.body(), StandardCharsets.UTF_8)).contains(profile.hex());

    for (Sha256 blob : List.of(method, evidence)) {
      HttpResponse<byte[]> bytes = Api.get("/artifacts/sha256/" + blob.hex());
      assertThat(bytes.statusCode()).isEqualTo(503);
      assertThat(bytes.headers().firstValue("Retry-After")).isPresent();
      assertThat(new String(bytes.body(), StandardCharsets.UTF_8))
          .contains("BLOB_STORE_UNAVAILABLE");
    }
    String logs = Docker.run("logs", "--since", "2m", ofc);
    assertThat(logs).contains("blob_store.unavailable").doesNotContain("test-only-minio-password");
  }

  /** Starts MinIO again and recreates the bucket, which was in its tmpfs. */
  private static void restartMinio(String s3) throws Exception {
    Docker.run("start", s3);
    for (int i = 0; i < 60; i++) {
      if (Docker.inspect(s3, "{{.State.Health.Status}}").equals("healthy")) {
        break;
      }
      Thread.sleep(1_000);
    }
    var settings = TestEnvironment.s3Settings();
    try (S3Client client =
        S3Client.builder()
            .region(Region.of(settings.region()))
            .endpointOverride(URI.create(java.util.Objects.requireNonNull(settings.endpoint())))
            .forcePathStyle(true)
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey())))
            .httpClient(UrlConnectionHttpClient.create())
            .build()) {
      // As the s3-bucket step of compose.test.yml: object lock, governance retention (PROJ-12)
      client.createBucket(b -> b.bucket(settings.bucket()).objectLockEnabledForBucket(true));
      client.putObjectLockConfiguration(b ->
          b.bucket(settings.bucket())
              .objectLockConfiguration(c ->
                  c.objectLockEnabled(ObjectLockEnabled.ENABLED)
                      .rule(r ->
                          r.defaultRetention(
                              d -> d.mode(ObjectLockRetentionMode.GOVERNANCE).days(1)))));
    }
  }

  private static Sha256 seed(String type, String id, String content, String mediaType)
      throws IOException {
    String heldUnder = "evidence".equals(type) ? null : id;
    return TestEnvironment.store()
        .store(
            PUBLISHER,
            new StoreRequest(type, mediaType, heldUnder, null),
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))
        .digest();
  }

  private static void waitForLivez() throws InterruptedException {
    for (int i = 0; i < 90; i++) {
      try {
        if (Api.get("/livez").statusCode() == 200) {
          return;
        }
      } catch (IOException e) {
        // not listening yet
      }
      Thread.sleep(1_000);
    }
    throw new AssertionError("/livez did not answer 200 after the restart");
  }
}
