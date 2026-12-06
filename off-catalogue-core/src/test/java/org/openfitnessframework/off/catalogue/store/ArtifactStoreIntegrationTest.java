package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException.Reason;
import org.openfitnessframework.off.catalogue.store.StoreResult.Outcome;
import org.slf4j.LoggerFactory;

class ArtifactStoreIntegrationTest {

  private static final Publisher PUBLISHER = new Publisher("test-publisher", null);

  private static final String JSON = "application/json";
  private static final Instant NOW = Instant.parse("2026-12-06T12:00:00.123456789Z");

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private FileBlobStore blobStore;
  private ArtifactStore store;
  private ListAppender<ILoggingEvent> logs;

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
    blobStore = new FileBlobStore(blobs);
    store = new ArtifactStore(pool, blobStore, Clock.fixed(NOW, ZoneOffset.UTC), temp);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ArtifactStore.class)).addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(ArtifactStore.class)).detachAppender(logs);
    pool.close();
  }

  private StoreResult put(String type, @Nullable String id, byte[] bytes) throws IOException {
    return store.store(
        PUBLISHER, new StoreRequest(type, JSON, id, null), new ByteArrayInputStream(bytes));
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private long blobCount() throws IOException {
    try (Stream<Path> files = Files.list(blobs.resolve("sha256"))) {
      return files.count();
    }
  }

  @Test
  void storesDatabaseTypesInPostgres() throws Exception {
    byte[] bytes = utf8("{\"a\":1}");
    StoreResult result = put("profile", "https://example.org/p", bytes);

    assertThat(result.outcome()).isEqualTo(Outcome.STORED);
    assertThat(result.digest()).isEqualTo(Sha256.of(bytes));
    Artifact artifact = store.find(result.digest()).orElseThrow();
    assertThat(artifact.type()).isEqualTo(ArtifactType.PROFILE);
    assertThat(artifact.mediaType()).isEqualTo(JSON);
    assertThat(artifact.size()).isEqualTo(bytes.length);
    assertThat(artifact.storedAt()).isEqualTo(Instant.parse("2026-12-06T12:00:00.123456Z"));
    assertThat(artifact.inBlobStore()).isFalse();
    try (InputStream in = store.open(artifact)) {
      assertThat(in.readAllBytes()).isEqualTo(bytes);
    }
    assertThat(store.bytesAvailable(artifact)).isTrue();
    assertThat(blobCount()).isZero();
    assertThat(count("SELECT count(*) FROM artifact WHERE content IS NOT NULL")).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"method", "schema", "schema-bundle", "codelist", "configuration", "evidence"})
  void storesBlobTypesInTheBlobStore(String type) throws Exception {
    byte[] bytes = utf8("bytes of a " + type);
    String id = "evidence".equals(type) ? null : "urn:x:" + type;
    StoreResult result = put(type, id, bytes);

    assertThat(blobs.resolve("sha256").resolve(result.digest().hex())).hasBinaryContent(bytes);
    Artifact artifact = store.find(result.digest()).orElseThrow();
    assertThat(artifact.inBlobStore()).isTrue();
    assertThat(store.bytesAvailable(artifact)).isTrue();
    try (InputStream in = store.open(artifact)) {
      assertThat(in.readAllBytes()).isEqualTo(bytes);
    }
    assertThat(count("SELECT count(*) FROM artifact WHERE content IS NOT NULL")).isZero();
    try (Stream<Path> left = Files.list(temp)) {
      assertThat(left).isEmpty();
    }
  }

  @Test
  void storesAnEmptyArtifact() throws Exception {
    StoreResult result = put("evidence", null, new byte[0]);
    assertThat(result.digest().hex())
        .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    assertThat(store.find(result.digest()).orElseThrow().size()).isZero();
    // The same empty bytes as a report are a different type: refused (AC-7)
    assertThatThrownBy(() -> put("report", "urn:empty", new byte[0]))
        .isInstanceOf(StoreRejectedException.class);
  }

  @Test
  void refusesUnknownTypes() throws Exception {
    assertRejected(
        new StoreRequest("credential", JSON, "urn:a", null), Reason.UNKNOWN_ARTIFACT_TYPE);
    assertRejected(new StoreRequest("Report", JSON, "urn:a", null), Reason.UNKNOWN_ARTIFACT_TYPE);
  }

  @Test
  void refusesInvalidMediaTypes() throws Exception {
    assertRejected(new StoreRequest("report", "json", "urn:a", null), Reason.INVALID_MEDIA_TYPE);
  }

  @Test
  void refusesADigestMismatch() throws Exception {
    String other = Sha256.of(utf8("other")).hex();
    assertRejected(new StoreRequest("report", JSON, "urn:a", other), Reason.DIGEST_MISMATCH);
    assertRejected(new StoreRequest("evidence", JSON, null, other), Reason.DIGEST_MISMATCH);
    assertRejected(
        new StoreRequest("report", JSON, "urn:a", other.toUpperCase(java.util.Locale.ROOT)),
        Reason.INVALID_EXPECTED_DIGEST);
  }

  @Test
  void acceptsAMatchingExpectedDigest() throws Exception {
    byte[] bytes = utf8("expected");
    StoreResult result =
        store.store(
            PUBLISHER,
            new StoreRequest("evidence", "text/plain", null, Sha256.of(bytes).hex()),
            new ByteArrayInputStream(bytes));
    assertThat(result.outcome()).isEqualTo(Outcome.STORED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"report", "profile", "definition"})
  void refusesDatabaseTypesLargerThan1MiB(String type) throws Exception {
    byte[] tooLarge = new byte[ArtifactStore.MAX_DATABASE_SIZE + 1];
    assertThatThrownBy(() -> put(type, "urn:big", tooLarge))
        .isInstanceOfSatisfying(
            StoreRejectedException.class, e -> assertThat(e.reason()).isEqualTo(Reason.TOO_LARGE));
    assertThat(count("SELECT count(*) FROM artifact")).isZero();

    assertThat(put(type, "urn:max", new byte[ArtifactStore.MAX_DATABASE_SIZE]).outcome())
        .isEqualTo(Outcome.STORED);
  }

  @Test
  void blobTypesMayBeLargerThan1MiB() throws Exception {
    assertThat(put("schema", "urn:big", new byte[2 * ArtifactStore.MAX_DATABASE_SIZE]).outcome())
        .isEqualTo(Outcome.STORED);
  }

  @Test
  void enforcesTheIdRules() throws Exception {
    assertRejected(new StoreRequest("report", JSON, null, null), Reason.ID_REQUIRED);
    assertRejected(new StoreRequest("method", JSON, null, null), Reason.ID_REQUIRED);
    assertRejected(new StoreRequest("report", JSON, "not a uri", null), Reason.INVALID_ID);
    assertRejected(
        new StoreRequest("report", JSON, "https://e.org/" + "a".repeat(2048), null),
        Reason.INVALID_ID);
    assertRejected(new StoreRequest("evidence", JSON, "urn:e", null), Reason.ID_NOT_ALLOWED);
  }

  private void assertRejected(StoreRequest request, Reason reason)
      throws SQLException, IOException {
    assertThatThrownBy(
            () -> store.store(PUBLISHER, request, new ByteArrayInputStream(utf8("content"))))
        .isInstanceOfSatisfying(
            StoreRejectedException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    assertThat(count("SELECT count(*) FROM artifact")).isZero();
    assertThat(blobCount()).isZero();
  }

  @Test
  void sameBytesUnderAnotherIdOnlyAddTheId() throws Exception {
    byte[] bytes = utf8("shared");
    Sha256 digest = put("schema", "urn:a", bytes).digest();
    Files.setLastModifiedTime(
        blobs.resolve("sha256").resolve(digest.hex()),
        java.nio.file.attribute.FileTime.from(Instant.EPOCH));

    assertThat(put("schema", "urn:b", bytes).outcome()).isEqualTo(Outcome.ID_ADDED);
    assertThat(put("schema", "urn:b", bytes).outcome()).isEqualTo(Outcome.UNCHANGED);
    assertThat(store.ids(digest, 100)).containsExactly("urn:a", "urn:b");
    // No bytes written again
    assertThat(Files.getLastModifiedTime(blobs.resolve("sha256").resolve(digest.hex())).toInstant())
        .isEqualTo(Instant.EPOCH);
    assertThat(count("SELECT count(*) FROM artifact")).isEqualTo(1);

    byte[] report = utf8("report");
    put("report", "urn:r1", report);
    assertThat(put("report", "urn:r2", report).outcome()).isEqualTo(Outcome.ID_ADDED);
    assertThat(put("report", "urn:r2", report).outcome()).isEqualTo(Outcome.UNCHANGED);
    assertThat(put("evidence", null, utf8("ev")).outcome()).isEqualTo(Outcome.STORED);
    assertThat(put("evidence", null, utf8("ev")).outcome()).isEqualTo(Outcome.UNCHANGED);
  }

  @Test
  void refusesTheSameBytesWithAnotherTypeOrMediaType() throws Exception {
    byte[] bytes = utf8("{\"report\":true}");
    Sha256 digest = put("report", "urn:r", bytes).digest();

    // EC-4: report first, then evidence
    assertThatThrownBy(() -> put("evidence", null, bytes))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(Reason.CONFLICTING_TYPE));
    assertThatThrownBy(() -> put("profile", "urn:p", bytes))
        .isInstanceOf(StoreRejectedException.class);
    assertThatThrownBy(() ->
            store.store(
                PUBLISHER,
                new StoreRequest("report", "text/plain", "urn:r", null),
                new ByteArrayInputStream(bytes)))
        .isInstanceOf(StoreRejectedException.class);

    Artifact artifact = store.find(digest).orElseThrow();
    assertThat(artifact.type()).isEqualTo(ArtifactType.REPORT);
    assertThat(artifact.mediaType()).isEqualTo(JSON);
    assertThat(store.ids(digest, 100)).containsExactly("urn:r");
    assertThat(blobCount()).isZero();

    byte[] schema = utf8("schema bytes");
    Sha256 schemaDigest = put("schema", "urn:s", schema).digest();
    assertThatThrownBy(() -> put("method", "urn:m", schema))
        .isInstanceOf(StoreRejectedException.class);
    assertThat(store.ids(schemaDigest, 100)).containsExactly("urn:s");
  }

  @Test
  void concurrentStoresKeepOneCopyAndAllSucceed() throws Exception {
    byte[] blob = utf8("concurrent evidence");
    byte[] report = utf8("concurrent report");
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Callable<StoreResult>> calls = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        String id = "urn:c" + i;
        calls.add(() -> put("method", id, blob));
        calls.add(() -> put("report", id + "r", report));
      }
      List<Outcome> outcomes = new ArrayList<>();
      for (Future<StoreResult> f : pool.invokeAll(calls)) {
        outcomes.add(f.get().outcome());
      }
      assertThat(outcomes).filteredOn(o -> o == Outcome.STORED).hasSize(2);
    } finally {
      pool.shutdown();
    }
    assertThat(count("SELECT count(*) FROM artifact")).isEqualTo(2);
    assertThat(count("SELECT count(*) FROM artifact_id")).isEqualTo(8);
    assertThat(blobCount()).isEqualTo(1);
  }

  @Test
  void aFailedDatabaseWriteLeavesNothingVisible() throws Exception {
    byte[] bytes = utf8("blob written, row not");
    Sha256 digest = Sha256.of(bytes);
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          "CREATE FUNCTION fail() RETURNS trigger LANGUAGE plpgsql AS"
              + " $$ BEGIN RAISE EXCEPTION 'injected'; END $$");
      s.execute(
          "CREATE TRIGGER fail BEFORE INSERT ON artifact_id FOR EACH ROW EXECUTE FUNCTION fail()");
    }

    assertThatThrownBy(() -> put("schema", "urn:fail", bytes)).isInstanceOf(RuntimeException.class);

    assertThat(blobStore.exists(digest)).isTrue();
    assertThat(store.find(digest)).isEmpty();
    assertThat(store.isHeldUnder("urn:fail", digest)).isFalse();
    assertThat(store.versions("urn:fail", null, 10).refs()).isEmpty();
  }

  @Test
  void logsStoredArtifactsWithoutBytes() throws Exception {
    byte[] bytes = utf8("secret-looking-content-123");
    Sha256 digest = put("report", "urn:log", bytes).digest();
    put("report", "urn:log2", bytes);
    put("codelist", "urn:cl", utf8("codelist-content"));

    List<String> lines = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    assertThat(lines)
        .filteredOn(l -> l.startsWith("artifact.stored"))
        .hasSize(2)
        .first()
        .isEqualTo(
            "artifact.stored digest="
                + digest
                + " artifactType=report size="
                + bytes.length
                + " location=database publisher=\"test-publisher\"");
    assertThat(lines)
        .anyMatch(l ->
            l.endsWith("artifactType=codelist size=16 location=file publisher=\"test-publisher\""));
    assertThat(String.join("\n", lines))
        .doesNotContain("secret-looking-content")
        .doesNotContain("codelist-content");
  }

  @Test
  void answersTheLookups() throws Exception {
    byte[] bytes = utf8("ids");
    Sha256 digest = put("definition", "urn:z", bytes).digest();
    put("definition", "urn:a", bytes);
    put("definition", "urn:M", bytes);

    assertThat(store.ids(digest, 2)).containsExactly("urn:M", "urn:a");
    assertThat(store.isHeldUnder("urn:a", digest)).isTrue();
    assertThat(store.isHeldUnder("urn:A", digest)).isFalse();
    assertThat(store.find(Sha256.of(utf8("unknown")))).isEmpty();
  }

  @Test
  void pagesTheVersionsOfAnIdOldestFirst() throws Exception {
    String id = "https://example.org/versions";
    List<Sha256> expected = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      Instant at = NOW.plusSeconds(i % 3); // equal times are ordered by digest
      ArtifactStore timed =
          new ArtifactStore(pool, blobStore, Clock.fixed(at, ZoneOffset.UTC), temp);
      byte[] bytes = utf8("version " + i);
      timed.store(
          PUBLISHER, new StoreRequest("profile", JSON, id, null), new ByteArrayInputStream(bytes));
      expected.add(Sha256.of(bytes));
    }
    put("profile", "https://example.org/other", utf8("other"));

    List<Sha256> seen = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      VersionsPage page = store.versions(id, cursor, 3);
      page.refs().forEach(r -> seen.add(r.artifact().digest()));
      assertThat(page.refs()).allMatch(r -> r.id().equals(id));
      cursor = page.next();
      pages++;
    } while (cursor != null);

    assertThat(pages).isEqualTo(3);
    assertThat(seen).containsExactlyInAnyOrderElementsOf(expected).doesNotHaveDuplicates();
    List<Instant> times = new ArrayList<>();
    for (Sha256 d : seen) {
      times.add(store.find(d).orElseThrow().storedAt());
    }
    assertThat(times).isSorted();
    for (int i = 1; i < seen.size(); i++) {
      if (times.get(i).equals(times.get(i - 1))) {
        assertThat(seen.get(i).hex()).isGreaterThan(seen.get(i - 1).hex());
      }
    }

    VersionsPage exact = store.versions(id, null, 7);
    assertThat(exact.refs()).hasSize(7);
    assertThat(exact.next()).isNull();
    assertThat(store.versions("urn:unknown", null, 100).refs()).isEmpty();
  }

  @Test
  void refusesBadCursorsAndLimits() throws Exception {
    put("profile", "urn:a", utf8("a"));
    put("profile", "urn:a", utf8("b"));
    String cursor = store.versions("urn:a", null, 1).next();
    assertThat(cursor).isNotNull();

    assertThatThrownBy(() -> store.versions("urn:b", cursor, 1))
        .isInstanceOf(InvalidCursorException.class);
    assertThatThrownBy(() -> store.versions("urn:a", "garbage", 1))
        .isInstanceOf(InvalidCursorException.class);
    assertThatThrownBy(() -> store.versions("urn:a", null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> store.versions("urn:a", null, 1001))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void reportsAMissingBlob() throws Exception {
    Sha256 digest = put("evidence", null, utf8("will vanish")).digest();
    Files.delete(blobs.resolve("sha256").resolve(digest.hex()));
    Artifact artifact = store.find(digest).orElseThrow();

    assertThat(store.bytesAvailable(artifact)).isFalse();
    assertThatThrownBy(() -> store.open(artifact)).isInstanceOf(BlobNotFoundException.class);
  }
}
