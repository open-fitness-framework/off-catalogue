package org.openfitnessframework.off.catalogue.e2e;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.s3.S3BlobStore;
import org.openfitnessframework.off.catalogue.store.s3.S3Settings;

/**
 * The test environment of {@code deploy/compose.test.yml} as seen from the CI runner: the OFC at
 * {@code BASE_URL}, PostgreSQL and MinIO on their published ports. The defaults are the
 * recognisable test values of the compose file; every value can be overridden by an environment
 * variable.
 */
final class TestEnvironment {

  private static final Object LOCK = new Object();
  private static @Nullable S3BlobStore blobStore;
  private static @Nullable ArtifactStore store;
  private static @Nullable TestGateway gateway;

  private TestEnvironment() {}

  static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  static String baseUrl() {
    String url = Objects.requireNonNull(System.getenv("BASE_URL"), "BASE_URL is not set");
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  /** The gateway issuer the OFC of the test environment expects. */
  static String gatewayIssuer() {
    return env("OFC_E2E_GATEWAY_ISSUER", "https://gateway.test/");
  }

  /** The gateway audience the OFC of the test environment expects. */
  static String gatewayAudience() {
    return env("OFC_E2E_GATEWAY_AUDIENCE", "off-catalogue-test");
  }

  /** The label claim the OFC of the test environment reads. */
  static String gatewayLabelClaim() {
    return env("OFC_E2E_GATEWAY_LABEL_CLAIM", "org_name");
  }

  /**
   * The test gateway: keys generated now, their JWKS served on all interfaces of the runner (port
   * 8099 by default), where the OFC container fetches it as {@code host.docker.internal}.
   */
  static TestGateway gateway() {
    synchronized (LOCK) {
      TestGateway existing = gateway;
      if (existing == null) {
        try {
          existing = new TestGateway();
          existing.start(
              env("OFC_E2E_GATEWAY_BIND", "0.0.0.0"),
              Integer.parseInt(env("OFC_E2E_GATEWAY_PORT", "8099")));
        } catch (java.io.IOException | java.security.GeneralSecurityException e) {
          throw new IllegalStateException("Cannot start the test gateway", e);
        }
        gateway = existing;
      }
      return existing;
    }
  }

  /**
   * The health token of the OFC under test: generated when the test environment starts ({@code
   * test-health-token} step of {@code deploy/compose.test.yml}) and read from the shared test
   * directory, or given as {@code OFC_E2E_HEALTH_TOKEN}.
   */
  static String healthToken() {
    String given = System.getenv("OFC_E2E_HEALTH_TOKEN");
    if (given != null && !given.isBlank()) {
      return given.strip();
    }
    Path file = Path.of(env("OFC_E2E_TLS_DIR", "/tmp/ofc-test-tls"), "health-token");
    try {
      return java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8).strip();
    } catch (java.io.IOException e) {
      throw new IllegalStateException("Cannot read the health token of the test environment", e);
    }
  }

  /** True when the pipeline's compose test environment runs (its containers can be controlled). */
  static boolean composeEnvironment() {
    return System.getenv("SERVICES") != null;
  }

  static S3Settings s3Settings() {
    return new S3Settings(
        env("OFC_E2E_S3_ENDPOINT", "http://localhost:9000"),
        "us-east-1",
        env("OFC_E2E_S3_BUCKET", "ofc-test"),
        env("OFC_E2E_S3_ACCESS_KEY_ID", "ofc-test"),
        env("OFC_E2E_S3_SECRET_ACCESS_KEY", "test-only-minio-password"),
        true,
        Duration.ofSeconds(5),
        Duration.ofSeconds(60));
  }

  static S3BlobStore blobStore() {
    synchronized (LOCK) {
      S3BlobStore existing = blobStore;
      if (existing == null) {
        existing = new S3BlobStore(s3Settings());
        blobStore = existing;
      }
      return existing;
    }
  }

  /** The store of the test environment, for seeding (there is no public write path). */
  static ArtifactStore store() {
    synchronized (LOCK) {
      ArtifactStore existing = store;
      if (existing == null) {
        HikariDataSource created =
            Database.pool(
                new DatabaseSettings(
                    env("OFC_E2E_DATABASE_URL", "jdbc:postgresql://localhost:5432/ofc"),
                    env("OFC_E2E_DATABASE_USER", "ofc"),
                    env("OFC_E2E_DATABASE_PASSWORD", "test-only-db-password")));
        existing =
            new ArtifactStore(
                created,
                blobStore(),
                Clock.systemUTC(),
                Path.of(System.getProperty("java.io.tmpdir")));
        store = existing;
      }
      return existing;
    }
  }
}
