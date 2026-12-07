package org.openfitnessframework.off.catalogue.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.search.DefinitionFilter;
import org.openfitnessframework.off.catalogue.search.DefinitionSearch;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;

/** PROJ-15 AC-21: the preview holds the core examples vendored by PROJ-11. */
class PreviewDataTest {

  private static final Path EXAMPLES = Path.of("..", "vendor", "off-specification", "examples");

  @TempDir Path dir;

  @Test
  void storesTheExamplesDirectly() throws Exception {
    try (EmbeddedPostgres postgres = EmbeddedPostgres.builder().start();
        HikariDataSource pool =
            Database.pool(
                new DatabaseSettings(
                    "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres",
                    "postgres",
                    null))) {
      Migrations.migrate(pool);
      PreviewData.Counts counts =
          PreviewData.load(
              pool,
              new FileBlobStore(Files.createDirectories(dir.resolve("blobs"))),
              EXAMPLES,
              Files.createDirectories(dir.resolve("tmp")));
      assertThat(counts).isEqualTo(new PreviewData.Counts(12, 3, 7, 3));
      assertThat(
              new DefinitionSearch(pool)
                  .page(new DefinitionFilter(null, null, false), null, 100)
                  .items())
          .hasSize(12);
    }
  }

  @Test
  void servesOnAllInterfacesWithTheFileStore() {
    assertThat(Preview.serveArguments(5432, Path.of("/tmp/b"), "3000"))
        .containsExactly(
            "serve",
            "--host=0.0.0.0",
            "--port=3000",
            "--database-url=jdbc:postgresql://localhost:5432/postgres",
            "--database-user=postgres",
            "--blob-store=file",
            "--blob-dir=/tmp/b");
  }
}
