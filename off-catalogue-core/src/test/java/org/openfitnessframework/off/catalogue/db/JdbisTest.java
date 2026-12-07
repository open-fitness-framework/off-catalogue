package org.openfitnessframework.off.catalogue.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.metrics.MetricValues;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/** PROJ-13: statements are timed under names from a fixed set; stores are counted by type. */
class JdbisTest {

  private static TestDatabase postgres;

  @TempDir Path temp;

  private HikariDataSource pool;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = new TestDatabase();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    pool = postgres.newDatabase();
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  @Test
  void namesStatementsByQueryConstantDefinedNameOrOther() {
    Jdbi jdbi = Jdbis.create(pool);
    long other = MetricValues.count(CatalogueMetrics.DB_QUERY_DURATION, Jdbis.OTHER);
    long named = MetricValues.count(CatalogueMetrics.DB_QUERY_DURATION, "Test.named");

    jdbi.withHandle(h -> h.createQuery("SELECT 1").mapTo(Integer.class).one());
    jdbi.withHandle(h ->
        h.createQuery("SELECT 2")
            .define(Jdbis.QUERY_ATTRIBUTE, "Test.named")
            .mapTo(Integer.class)
            .one());
    assertThatThrownBy(() -> jdbi.useHandle(h -> h.createUpdate("SELECT * FROM nowhere").execute()))
        .isInstanceOf(RuntimeException.class);

    assertThat(MetricValues.count(CatalogueMetrics.DB_QUERY_DURATION, Jdbis.OTHER) - other)
        .isGreaterThanOrEqualTo(1);
    assertThat(MetricValues.count(CatalogueMetrics.DB_QUERY_DURATION, "Test.named") - named)
        .isEqualTo(1);
  }

  @Test
  void aStoreCountsTheArtifactAndTimesItsQueriesByName() throws IOException {
    ArtifactStore store =
        new ArtifactStore(pool, new FileBlobStore(temp.resolve("blobs")), Clock.systemUTC(), temp);
    double stored = CatalogueMetrics.ARTIFACTS_STORED.labelValues("codelist").get();
    long inserts =
        MetricValues.count(CatalogueMetrics.DB_QUERY_DURATION, "ArtifactQueries.INSERT_ARTIFACT");
    byte[] bytes = "{\"metered\":true}".getBytes(StandardCharsets.UTF_8);

    store.store(
        new Publisher("metrics-sub", null),
        new StoreRequest("codelist", "application/json", "urn:x:metered", null),
        new ByteArrayInputStream(bytes));
    store.store(
        new Publisher("metrics-sub", null),
        new StoreRequest("codelist", "application/json", "urn:x:metered", null),
        new ByteArrayInputStream(bytes));

    assertThat(CatalogueMetrics.ARTIFACTS_STORED.labelValues("codelist").get() - stored)
        .isEqualTo(1);
    assertThat(
            MetricValues.count(
                    CatalogueMetrics.DB_QUERY_DURATION, "ArtifactQueries.INSERT_ARTIFACT")
                - inserts)
        .isGreaterThanOrEqualTo(1);
  }
}
