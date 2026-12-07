package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;

/** PROJ-12 AC-11, AC-14, AC-15, AC-17 to AC-19: {@code ofc artifact delete | lift-deletion}. */
class ArtifactCommandTest {

  private static EmbeddedPostgres postgres;
  private static int databases;

  @TempDir Path blobs;
  @TempDir Path tmp;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private String url;
  private HikariDataSource pool;
  private ArtifactStore store;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.builder().start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    String name = "artifact_cmd_" + ++databases;
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    url = "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name;
    pool = Database.pool(new DatabaseSettings(url, "postgres", null));
    Migrations.migrate(pool);
    store = new ArtifactStore(pool, new FileBlobStore(blobs), Clock.systemUTC(), tmp);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private int ofc(String... args) {
    List<String> all = new ArrayList<>(List.of(args));
    all.addAll(List.of("--database-url", url, "--database-user", "postgres"));
    if (args.length > 1 && args[1].equals("delete")) {
      all.addAll(List.of("--blob-store", "file", "--blob-dir", blobs.toString()));
    }
    return Ofc.commandLine(new PrintWriter(out, true), new PrintWriter(err, true))
        .execute(all.toArray(String[]::new));
  }

  private Sha256 put(String type, String id, String content) throws IOException {
    return store
        .store(
            new Publisher("alice", "Alice"),
            new StoreRequest(type, "text/plain", id, null),
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)))
        .digest();
  }

  @Test
  void deletesAndPrintsTheTombstoneAndARepeatedRunKeepsIt() throws Exception {
    Sha256 digest = put("method", "urn:m:1", "method bytes");
    Path file = blobs.resolve("sha256").resolve(digest.hex());
    assertThat(file).exists();

    assertThat(ofc("artifact", "delete", "--digest", digest.hex(), "--reason", "copyright"))
        .isZero();
    assertThat(out.toString())
        .contains("Digest: " + digest)
        .contains("Artifact type: method")
        .contains("Deleted at: ")
        .contains("Reason: copyright");
    assertThat(file).doesNotExist();
    assertThat(store.find(digest)).isEmpty();

    // AC-15
    out.getBuffer().setLength(0);
    assertThat(ofc("artifact", "delete", "--digest", digest.hex(), "--reason", "other")).isZero();
    assertThat(out.toString()).startsWith("Already deleted").contains("Reason: copyright");

    // AC-18, AC-19
    out.getBuffer().setLength(0);
    assertThat(ofc("artifact", "lift-deletion", "--digest", digest.hex())).isZero();
    assertThat(out.toString()).contains("Deletion lifted: " + digest.hex());
    assertThat(store.tombstone(digest)).isEmpty();
    assertThat(ofc("artifact", "lift-deletion", "--digest", digest.hex())).isEqualTo(2);
    assertThat(err.toString()).contains("is not deleted");
  }

  @Test
  void refusesInvalidInputWithExitCode2() throws Exception {
    Sha256 digest = put("method", "urn:m:2", "more bytes");
    // AC-14
    assertThat(ofc("artifact", "delete", "--digest", digest.hex())).isEqualTo(2);
    assertThat(err.toString()).contains("personal-data, copyright, illegal-content");
    assertThat(ofc("artifact", "delete", "--digest", digest.hex(), "--reason", "spam"))
        .isEqualTo(2);
    assertThat(ofc("artifact", "delete", "--digest", "XYZ", "--reason", "other")).isEqualTo(2);
    assertThat(ofc("artifact", "delete", "--reason", "other")).isEqualTo(2);
    assertThat(ofc("artifact", "delete", "--digest", "0".repeat(64), "--reason", "other"))
        .isEqualTo(2);
    assertThat(err.toString()).contains("does not hold");
    assertThat(ofc("artifact", "lift-deletion", "--digest", "nope")).isEqualTo(2);
    assertThat(ofc("artifact")).isEqualTo(2);
    assertThat(store.find(digest)).isPresent();
  }

  @Test
  void aBlobStoreThatCannotDeleteLeavesTheTombstoneAndExits3() throws Exception {
    Sha256 digest = put("method", "urn:m:3", "stuck bytes");
    Path file = blobs.resolve("sha256").resolve(digest.hex());
    // A non-empty directory in place of the object: the blob store cannot remove it
    Files.delete(file);
    Files.createDirectories(file.resolve("x"));

    // AC-17
    assertThat(ofc("artifact", "delete", "--digest", digest.hex(), "--reason", "personal-data"))
        .isEqualTo(3);
    assertThat(out.toString()).contains("Digest: " + digest).contains("Reason: personal-data");
    assertThat(err.toString()).contains("Run the command again");
    assertThat(store.tombstone(digest)).isPresent();

    Files.delete(file.resolve("x"));
    assertThat(ofc("artifact", "delete", "--digest", digest.hex(), "--reason", "other")).isZero();
    assertThat(file).doesNotExist();
  }
}
