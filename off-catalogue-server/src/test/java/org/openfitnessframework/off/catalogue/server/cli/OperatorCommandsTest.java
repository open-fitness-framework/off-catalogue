package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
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
import org.openfitnessframework.off.catalogue.store.StoreRequest;

/** AC-23 to AC-26, EC-10: {@code ofc ownership reassign} and {@code ofc publisher pseudonymise}. */
class OperatorCommandsTest {

  private static EmbeddedPostgres postgres;
  private static int databases;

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
    String name = "operator_" + ++databases;
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    url = "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name;
    pool = Database.pool(new DatabaseSettings(url, "postgres", null));
    Migrations.migrate(pool);
    store = new ArtifactStore(pool, new FileBlobStore(tmp), Clock.systemUTC(), tmp);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private int ofc(String... args) {
    String[] all = new String[args.length + 4];
    System.arraycopy(args, 0, all, 0, args.length);
    all[args.length] = "--database-url";
    all[args.length + 1] = url;
    all[args.length + 2] = "--database-user";
    all[args.length + 3] = "postgres";
    return Ofc.commandLine(new PrintWriter(out, true), new PrintWriter(err, true)).execute(all);
  }

  private void put(String sub, String type, String id, String content) throws IOException {
    store.store(
        new Publisher(sub, "Label of " + sub),
        new StoreRequest(type, "application/json", id, null),
        new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
  }

  private @Nullable String owner(String id) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT owner_sub FROM held_id WHERE id = '" + id + "'")) {
      rs.next();
      return rs.getString(1);
    }
  }

  @Test
  void reassignsOneIdOrEveryIdOfASub() throws Exception {
    put("alice", "profile", "urn:a:1", "{\"a\":1}");
    put("alice", "definition", "urn:a:2", "{\"a\":2}");

    assertThat(ofc("ownership", "reassign", "--to", "bob", "--id", "urn:a:1")).isZero();
    assertThat(out.toString()).isEqualTo("Ids changed: 1" + System.lineSeparator());
    assertThat(owner("urn:a:1")).isEqualTo("bob");

    assertThat(ofc("ownership", "reassign", "--from", "alice", "--to", "carol")).isZero();
    assertThat(out.toString()).endsWith("Ids changed: 1" + System.lineSeparator());
    assertThat(owner("urn:a:2")).isEqualTo("carol");
  }

  @Test
  void saysSoWhenNothingChanges() throws Exception {
    put("alice", "profile", "urn:n:1", "{\"n\":1}");

    assertThat(ofc("ownership", "reassign", "--to", "alice", "--id", "urn:n:1")).isZero();
    assertThat(out.toString()).startsWith("Nothing changed");
    assertThat(ofc("publisher", "pseudonymise", "--sub", "nobody")).isZero();
    assertThat(out.toString())
        .contains("Nothing changed: no records of this sub. Records changed: 0");
  }

  @Test
  void refusesInvalidInputWithExitCode2() throws Exception {
    put("alice", "profile", "urn:i:1", "{\"i\":1}");
    put("alice", "report", "urn:i:report", "{\"i\":2}");

    assertThat(ofc("ownership", "reassign", "--to", "bob")).isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--to", "bob", "--id", "urn:i:1", "--from", "alice"))
        .isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--to", "", "--id", "urn:i:1")).isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--to", "erased:x", "--id", "urn:i:1")).isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--to", "bob", "--id", "urn:i:unknown")).isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--to", "bob", "--id", "urn:i:report")).isEqualTo(2);
    assertThat(ofc("ownership", "reassign", "--id", "urn:i:1")).isEqualTo(2);
    assertThat(ofc("publisher", "pseudonymise", "--sub", "")).isEqualTo(2);
    assertThat(ofc("ownership")).isEqualTo(2);
    assertThat(ofc("publisher")).isEqualTo(2);

    assertThat(err.toString())
        .contains("Give exactly one of --id and --from.")
        .contains("does not hold this id")
        .contains("Report ids have no owner")
        .contains("Nothing was changed.");
    assertThat(out.toString()).isEmpty();
    assertThat(owner("urn:i:1")).isEqualTo("alice");
  }

  @Test
  void pseudonymisesASub() throws Exception {
    put("alice", "profile", "urn:p:1", "{\"p\":1}");
    put("alice", "report", "urn:p:r", "{\"p\":2}");

    assertThat(ofc("publisher", "pseudonymise", "--sub", "alice")).isZero();

    String[] lines = out.toString().split(System.lineSeparator(), -1);
    assertThat(lines[0]).matches("Pseudonym: erased:[0-9a-f-]{36}");
    assertThat(lines[1]).isEqualTo("Records changed: 5 (ids owned: 1, provenance: 4)");
    assertThat(owner("urn:p:1")).isEqualTo(lines[0].substring("Pseudonym: ".length()));
  }

  @Test
  void anUnreachableDatabaseIsAnInternalError() {
    url = "jdbc:postgresql://127.0.0.1:1/ofc";
    assertThat(ofc("publisher", "pseudonymise", "--sub", "alice"))
        .isEqualTo(Ofc.EXIT_INTERNAL_ERROR);
  }
}
