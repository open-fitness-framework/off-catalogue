package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseReadiness;
import org.openfitnessframework.off.catalogue.server.Http;
import picocli.CommandLine;

class OfcTest {

  private static EmbeddedPostgres postgres;

  @TempDir Path tmp;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  @BeforeAll
  static void startPostgres() throws IOException, SQLException {
    postgres = EmbeddedPostgres.builder().start();
    try (Connection connection = postgres.getPostgresDatabase().getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("CREATE ROLE ofc LOGIN PASSWORD 'test-only-db-password'");
      statement.execute("CREATE DATABASE ofc OWNER ofc");
    }
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private static String url() {
    return "jdbc:postgresql://localhost:" + postgres.getPort() + "/ofc";
  }

  private static int closedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private CommandLine ofc() {
    return Ofc.commandLine(new PrintWriter(out, true), new PrintWriter(err, true));
  }

  private Path passwordFile() throws IOException {
    Path file = tmp.resolve("db-password");
    Files.writeString(file, "test-only-db-password\n", StandardCharsets.UTF_8);
    return file;
  }

  @Test
  void withoutCommandIsAUsageError() {
    assertThat(ofc().execute()).isEqualTo(Ofc.EXIT_USAGE);
    assertThat(err.toString()).contains("Missing command");
  }

  @Test
  void unknownOptionIsAUsageError() {
    assertThat(ofc().execute("serve", "--no-such-option")).isEqualTo(Ofc.EXIT_USAGE);
  }

  @Test
  void printsTheVersion() {
    assertThat(ofc().execute("version")).isZero();
    assertThat(out.toString()).startsWith("ofc ").contains("OFF specification 0.3-draft");
  }

  @Test
  void versionOptionPrintsTheSameLine() {
    assertThat(ofc().execute("--version")).isZero();
    assertThat(out.toString()).startsWith("ofc ").contains("OFF specification 0.3-draft");
  }

  @Test
  void versionUsesTheImageBuildArguments() {
    assertThat(VersionCommand.describe(Map.of("OFC_VERSION", "1.2.3", "OFC_GIT_COMMIT", "abc123")))
        .isEqualTo("ofc 1.2.3 (commit abc123), OFF specification 0.3-draft");
    assertThat(VersionCommand.describe(Map.of("OFC_VERSION", " "))).startsWith("ofc dev,");
  }

  @Test
  void migrateAppliesTheMigrationsAndIsIdempotent() throws IOException {
    String[] args = {
      "migrate",
      "--database-url",
      url(),
      "--database-user",
      "ofc",
      "--database-password-file",
      passwordFile().toString()
    };
    assertThat(ofc().execute(args)).isZero();
    assertThat(ofc().execute(args)).isZero();
    assertThat(out.toString()).contains("Migrations applied: 2").contains("Migrations applied: 0");
  }

  @Test
  void migrateWithoutDatabaseUrlIsAUsageError() {
    assertThat(ofc().execute("migrate")).isEqualTo(Ofc.EXIT_USAGE);
    assertThat(err.toString()).contains("OFC_DATABASE_URL");
  }

  @Test
  void migrateWithAnInvalidUrlIsAUsageError() {
    assertThat(ofc().execute("migrate", "--database-url", "jdbc:mysql://db/ofc"))
        .isEqualTo(Ofc.EXIT_USAGE);
  }

  @Test
  void migrateWithAMissingPasswordFileIsAUsageError() {
    Path missing = tmp.resolve("missing");
    assertThat(
            ofc()
                .execute(
                    "migrate",
                    "--database-url",
                    url(),
                    "--database-password-file",
                    missing.toString()))
        .isEqualTo(Ofc.EXIT_USAGE);
    assertThat(err.toString()).contains("password file");
  }

  @Test
  void migrateAgainstAnUnreachableDatabaseIsAnInternalError() throws IOException {
    String unreachable = "jdbc:postgresql://localhost:" + closedPort() + "/ofc";
    assertThat(ofc().execute("migrate", "--database-url", unreachable))
        .isEqualTo(Ofc.EXIT_INTERNAL_ERROR);
    assertThat(err.toString()).startsWith("ofc: ");
  }

  @Test
  void serveIsReadyWithTheDatabase() throws IOException, InterruptedException {
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve)
        .parseArgs(
            "--port",
            "0",
            "--host",
            "127.0.0.1",
            "--database-url",
            url(),
            "--database-user",
            "ofc",
            "--database-password-file",
            passwordFile().toString(),
            "--blob-store",
            "file",
            "--blob-dir",
            tmp.resolve("blobs").toString());
    try (ServeCommand.Running running = serve.start()) {
      int port = running.app().port();
      assertThat(Http.get(port, "/livez").statusCode()).isEqualTo(200);
      assertThat(Http.get(port, "/readyz").statusCode()).isEqualTo(200);
      assertThat(Http.get(port, "/openapi.json").statusCode()).isEqualTo(200);
    }
  }

  @Test
  void serveStartsWithoutTheDatabaseAndIsNotReady() throws IOException, InterruptedException {
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve)
        .parseArgs(
            "--port",
            "0",
            "--host",
            "127.0.0.1",
            "--database-url",
            "jdbc:postgresql://localhost:" + closedPort() + "/ofc",
            "--blob-store",
            "file",
            "--blob-dir",
            tmp.resolve("blobs").toString());
    try (ServeCommand.Running running = serve.start()) {
      int port = running.app().port();
      assertThat(Http.get(port, "/livez").statusCode()).isEqualTo(200);
      HttpResponse<String> readyz = Http.get(port, "/readyz");
      assertThat(readyz.statusCode()).isEqualTo(503);
      assertThat(readyz.body()).doesNotContain("localhost").doesNotContain("jdbc");
    }
  }

  @Test
  void serveRejectsAnInvalidPort() {
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve).parseArgs("--port", "70000", "--database-url", url());
    org.assertj.core.api.Assertions.assertThatThrownBy(serve::start)
        .isInstanceOf(CommandLine.ParameterException.class)
        .hasMessageContaining("Invalid port");
  }

  @Test
  void serveClosesThePoolWhenThePortIsTaken() throws IOException {
    try (ServerSocket taken = new ServerSocket(0)) {
      ServeCommand serve = new ServeCommand();
      new CommandLine(serve)
          .parseArgs(
              "--port",
              String.valueOf(taken.getLocalPort()),
              "--host",
              "127.0.0.1",
              "--database-url",
              url(),
              "--blob-store",
              "file",
              "--blob-dir",
              tmp.resolve("blobs").toString());
      org.assertj.core.api.Assertions.assertThatThrownBy(serve::start)
          .isInstanceOf(RuntimeException.class);
    }
  }

  @Test
  void stripsOneLineEnd() {
    assertThat(DatabaseOptions.stripLineEnd("pw\n")).isEqualTo("pw");
    assertThat(DatabaseOptions.stripLineEnd("pw\r\n")).isEqualTo("pw");
    assertThat(DatabaseOptions.stripLineEnd("pw")).isEqualTo("pw");
    assertThat(DatabaseOptions.stripLineEnd("pw\n\n")).isEqualTo("pw\n");
  }

  @Test
  void readinessUsesThePasswordFromTheFile() throws IOException {
    DatabaseOptions options = new DatabaseOptions();
    options.url = url();
    options.user = "ofc";
    options.passwordFile = passwordFile();
    CommandLine commandLine = new CommandLine(new MigrateCommand());
    try (HikariDataSource pool = Database.pool(options.settings(commandLine.getCommandSpec()))) {
      assertThat(new DatabaseReadiness(pool, Database.CONNECTION_TIMEOUT).isReady()).isTrue();
    }
  }

  private ServeCommand serve(String... args) {
    ServeCommand serve = new ServeCommand();
    String[] all = new String[args.length + 6];
    all[0] = "--port";
    all[1] = "0";
    all[2] = "--host";
    all[3] = "127.0.0.1";
    all[4] = "--database-url";
    all[5] = url();
    System.arraycopy(args, 0, all, 6, args.length);
    new CommandLine(serve).parseArgs(all);
    return serve;
  }

  private static void assertUsageError(ServeCommand serve, String message) {
    org.assertj.core.api.Assertions.assertThatThrownBy(serve::start)
        .isInstanceOf(CommandLine.ParameterException.class)
        .hasMessageContaining(message);
  }

  @Test
  void serveNeedsABlobStore() {
    assertUsageError(serve(), "OFC_BLOB_STORE");
    assertUsageError(serve("--blob-store", "ftp"), "Unknown blob store");
    assertUsageError(serve("--blob-store", "file"), "OFC_BLOB_DIR");
  }

  @Test
  void serveRefusesABlockedBlobDirectory() throws IOException {
    Path file = tmp.resolve("not-a-dir");
    Files.writeString(file, "x");
    assertUsageError(
        serve("--blob-store", "file", "--blob-dir", file.toString()), "blob directory");
  }

  @Test
  void serveChecksTheS3Settings() throws IOException {
    Path secret = tmp.resolve("s3-secret");
    Files.writeString(secret, "test-only-minio-password\n", StandardCharsets.UTF_8);
    assertUsageError(serve("--blob-store", "s3"), "OFC_S3_BUCKET");
    assertUsageError(serve("--blob-store", "s3", "--s3-bucket", "b"), "OFC_S3_ACCESS_KEY_ID");
    assertUsageError(
        serve("--blob-store", "s3", "--s3-bucket", "b", "--s3-access-key-id", "k"),
        "OFC_S3_SECRET_ACCESS_KEY_FILE");
    assertUsageError(
        serve(
            "--blob-store",
            "s3",
            "--s3-bucket",
            "b",
            "--s3-access-key-id",
            "k",
            "--s3-secret-access-key-file",
            tmp.resolve("missing").toString()),
        "secret access key file");
    assertUsageError(
        serve(
            "--blob-store",
            "s3",
            "--s3-bucket",
            "b",
            "--s3-access-key-id",
            "k",
            "--s3-secret-access-key-file",
            secret.toString(),
            "--s3-endpoint",
            "s3:9000"),
        "Invalid S3 endpoint");
    assertUsageError(
        serve(
            "--blob-store",
            "s3",
            "--s3-bucket",
            "b",
            "--s3-access-key-id",
            "k",
            "--s3-secret-access-key-file",
            secret.toString(),
            "--s3-region",
            " "),
        "Invalid S3 settings");
  }

  @Test
  void serveStartsWithAnUnreachableS3Store() throws IOException, InterruptedException {
    Path secret = tmp.resolve("s3-secret");
    Files.writeString(secret, "test-only-minio-password", StandardCharsets.UTF_8);
    ServeCommand serve =
        serve(
            "--database-user",
            "ofc",
            "--database-password-file",
            passwordFile().toString(),
            "--blob-store",
            "S3",
            "--s3-endpoint",
            "http://127.0.0.1:" + closedPort(),
            "--s3-bucket",
            "ofc-test",
            "--s3-access-key-id",
            "ofc-test",
            "--s3-secret-access-key-file",
            secret.toString(),
            "--s3-path-style",
            "true",
            "--public-base-url",
            "https://catalogue.example.org");
    assertThat(
            ofc()
                .execute(
                    "migrate",
                    "--database-url",
                    url(),
                    "--database-user",
                    "ofc",
                    "--database-password-file",
                    passwordFile().toString()))
        .isZero();
    try (ServeCommand.Running running = serve.start()) {
      int port = running.app().port();
      assertThat(Http.get(port, "/livez").statusCode()).isEqualTo(200);
      assertThat(Http.get(port, "/v1/artifacts?id=urn:a").statusCode()).isEqualTo(200);
      assertThat(Http.get(port, "/artifacts/sha256/" + "a".repeat(64)).statusCode()).isEqualTo(404);
    }
  }

  @Test
  void serveRefusesAnInvalidPublicBaseUrl() {
    assertUsageError(
        serve(
            "--blob-store",
            "file",
            "--blob-dir",
            tmp.resolve("blobs").toString(),
            "--public-base-url",
            "ftp://example.org"),
        "public base URL");
  }
}
