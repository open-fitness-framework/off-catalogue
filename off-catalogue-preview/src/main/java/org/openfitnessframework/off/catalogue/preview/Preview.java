package org.openfitnessframework.off.catalogue.preview;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.server.cli.Ofc;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;

/**
 * Starts the preview: embedded PostgreSQL in a temporary folder, migrated; a filesystem blob store;
 * the vendored examples stored ({@link PreviewData}); then {@code ofc serve} on {@code $PORT} on
 * all interfaces, without a gateway (the write endpoints stay off). Runs until the process is
 * stopped.
 *
 * <p>Environment: {@code PORT} (default 8080), {@code OFC_PREVIEW_EXAMPLES} (default {@code
 * vendor/off-specification/examples}), and the optional {@code OFC_OPERATOR_*} settings, which
 * {@code ofc serve} reads itself.
 */
public final class Preview {

  private Preview() {}

  /** The arguments of {@code ofc serve} for the started database and blob folder. */
  static List<String> serveArguments(int databasePort, Path blobDir, String port) {
    List<String> args = new ArrayList<>();
    args.add("serve");
    args.add("--host=0.0.0.0");
    args.add("--port=" + port);
    args.add("--database-url=jdbc:postgresql://localhost:" + databasePort + "/postgres");
    args.add("--database-user=postgres");
    args.add("--blob-store=file");
    args.add("--blob-dir=" + blobDir);
    return args;
  }

  /**
   * Entry point.
   *
   * @param args none
   * @throws IOException if the temporary folders or the database cannot be created
   */
  public static void main(String[] args) throws IOException {
    Map<String, String> env = System.getenv();
    PrintStream out = new PrintStream(System.err, true, StandardCharsets.UTF_8);
    Path work = Files.createTempDirectory("ofc-preview");
    Path blobs = Files.createDirectories(work.resolve("blobs"));
    Path temp = Files.createDirectories(work.resolve("tmp"));
    EmbeddedPostgres postgres =
        EmbeddedPostgres.builder()
            .setDataDirectory(work.resolve("pg"))
            .setCleanDataDirectory(true)
            .start();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try {
                    postgres.close();
                  } catch (IOException e) {
                    throw new UncheckedIOException(e);
                  }
                },
                "ofc-preview-postgres"));
    try (HikariDataSource pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres",
                "postgres",
                null))) {
      Migrations.migrate(pool);
      Path examples =
          Path.of(env.getOrDefault("OFC_PREVIEW_EXAMPLES", "vendor/off-specification/examples"));
      PreviewData.Counts counts = PreviewData.load(pool, new FileBlobStore(blobs), examples, temp);
      out.println(
          "ofc-preview: stored "
              + counts.definitions()
              + " definitions, "
              + counts.profiles()
              + " profiles, "
              + counts.reports()
              + " reports and "
              + counts.configurations()
              + " configurations from "
              + examples);
    }
    String port = env.getOrDefault("PORT", "8080");
    Ofc.main(serveArguments(postgres.getPort(), blobs, port).toArray(String[]::new));
  }
}
