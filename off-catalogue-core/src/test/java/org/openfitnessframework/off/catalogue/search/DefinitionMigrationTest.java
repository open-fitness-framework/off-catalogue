package org.openfitnessframework.off.catalogue.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * V9 (PROJ-15) on a database of V8: definitions withdrawn before it carry their withdrawal time on
 * the published version afterwards, so that the definitions list leaves them out.
 */
class DefinitionMigrationTest {

  private static final Instant WITHDRAWN = Instant.parse("2026-12-01T08:00:00Z");

  private static EmbeddedPostgres postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  @BeforeAll
  static void start() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stop() throws IOException {
    postgres.close();
  }

  @Test
  void marksDefinitionsWithdrawnBeforeIt() throws Exception {
    try (HikariDataSource pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres",
                "postgres",
                null))) {
      Flyway.configure()
          .dataSource(pool)
          .locations(Migrations.LOCATION)
          .target("8")
          .load()
          .migrate();
      DocumentPublication publication =
          new DocumentPublication(
              new ArtifactStore(pool, new FileBlobStore(blobs), Clock.systemUTC(), temp));
      Publisher alice = new Publisher("alice", null);
      Sha256 kept = publish(publication, alice, definition("https://defs.example/a", "1"));
      Sha256 withdrawn = publish(publication, alice, definition("https://defs.example/b", "1"));
      try (Connection c = pool.getConnection();
          PreparedStatement insert =
              c.prepareStatement(
                  "INSERT INTO artifact_withdrawal (digest, withdrawn_at) VALUES (?, ?)")) {
        insert.setString(1, withdrawn.hex());
        insert.setTimestamp(2, Timestamp.from(WITHDRAWN));
        insert.executeUpdate();
      }

      assertThat(Migrations.migrate(pool)).isEqualTo(1);

      DefinitionSearch search = new DefinitionSearch(pool);
      assertThat(search.page(new DefinitionFilter(null, null, false), null, 10).items())
          .extracting(DefinitionItem::digest)
          .containsExactly(kept);
      assertThat(search.page(new DefinitionFilter(null, null, true), null, 10).items())
          .extracting(DefinitionItem::withdrawnAt)
          .containsExactly(null, WITHDRAWN);
    }
  }

  private static Sha256 publish(
      DocumentPublication publication, Publisher publisher, String document) {
    return publication
        .publishDefinition(publisher, document.getBytes(StandardCharsets.UTF_8), null)
        .digest();
  }
}
