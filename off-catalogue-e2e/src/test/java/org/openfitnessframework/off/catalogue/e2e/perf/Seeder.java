package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyIn;

/**
 * Writes the rows of a data set the way the OFC stores them (AC-4, AC-5): what report ingest,
 * profile and definition publication, withdrawal and legal deletion write, computed with the OFC's
 * own key functions, in bulk with binary {@code COPY}.
 *
 * <p>For speed the foreign keys, primary and unique keys and indexes of every catalogue table are
 * read from the database, dropped, and recreated from their own definitions after the load, so the
 * schema is exactly what the migrations of the branch made (EC-8). Each table is truncated and
 * loaded in one transaction with {@code FREEZE}, so its rows are visible to every later transaction
 * without a vacuum; then every table is analysed.
 */
final class Seeder {

  /** The migrations' own table: never touched. */
  static final String FLYWAY = "flyway_schema_history";

  /** The tables the seeder fills, with the columns it writes, in COPY order. */
  static final Map<String, String> COLUMNS = new LinkedHashMap<>();

  static {
    COLUMNS.put(
        "artifact", "digest, artifact_type, media_type, size, stored_at, location, content");
    COLUMNS.put("artifact_id", "id, digest, stored_at");
    COLUMNS.put("held_id", "id, artifact_type, owner_sub, created_at");
    COLUMNS.put("artifact_provenance", "digest, publisher_sub, publisher_label, recorded_at");
    COLUMNS.put(
        "artifact_id_provenance", "id, digest, publisher_sub, publisher_label, recorded_at");
    COLUMNS.put("published_version", "digest, id, version, artifact_type, name, kind, purpose_id");
    COLUMNS.put("report", "digest, id, issuer, kid, series, payload_jcs, ingested_at");
    COLUMNS.put("issuer_entry", "issuer, first_report_at, last_report_at, report_count");
    COLUMNS.put("issuer_kid", "issuer, kid_key, kid, first_report_at, last_report_at");
    COLUMNS.put(
        "report_entry",
        "digest, stored_at, issuer, asset_id, asset_key, representation_id, representation_key,"
            + " snapshot_id, snapshot_key, digest_kind, subject_digest_algorithm, subject_digest,"
            + " issued_at, valid_from, valid_until, assessment_ended_at, statement_count,"
            + " withdrawn_at");
    COLUMNS.put(
        "report_statement",
        "digest, statement_key, ref_key, definition_key, parameters_key, stored_at, position,"
            + " definition_id, definition_algorithm, definition_digest, parameters, withdrawn_at");
    COLUMNS.put(
        "profile_entry",
        "digest, stored_at, id, version, name, purpose_id, purpose_key, withdrawn_at");
    COLUMNS.put("profile_requirement", "digest, position, requirement_id, statement_key");
    COLUMNS.put(
        "profile_definition",
        "digest, ref_key, definition_key, stored_at, position, definition_id, definition_algorithm,"
            + " definition_digest, withdrawn_at");
    COLUMNS.put("artifact_withdrawal", "digest, withdrawn_at");
    COLUMNS.put("artifact_tombstone", "digest, artifact_type, deleted_at, reason");
  }

  /**
   * Tables loaded by several sessions at once: one session cannot parse their rows as fast as the
   * run generates them. They are truncated beforehand, loaded without FREEZE and vacuumed after.
   */
  static final Map<String, Integer> STREAMS = Map.of("report_statement", 3);

  static final String REPORT_MEDIA_TYPE = "application/vc+jwt";
  static final String DOCUMENT_MEDIA_TYPE = "application/json";

  /** How long after storing a seeded item was withdrawn, and a seeded report deleted. */
  static final Duration WITHDRAWN_AFTER = Duration.ofDays(50);

  static final Duration DELETED_AFTER = Duration.ofDays(100);

  private static final int CHUNK = 1 << 20;
  private static final byte[] POISON = new byte[0];

  private final Database db;
  private final DataSet data;
  private final int workers;
  private final AtomicReference<@Nullable Exception> failure = new AtomicReference<>();
  private final Map<String, BlockingQueue<byte[]>> queues = new LinkedHashMap<>();
  private final Map<String, long[]> rowCounts = new LinkedHashMap<>();

  /** The digests of the seeded reports by slot (for drawing values), filled by {@link #seed}. */
  private final byte[][] reportDigests;

  Seeder(Database db, DataSet data, int workers) {
    this.db = Objects.requireNonNull(db, "db");
    this.data = Objects.requireNonNull(data, "data");
    this.workers = Math.max(1, workers);
    this.reportDigests = new byte[data.config().slots()][];
  }

  /** The digest (hex) of the report of a slot, deleted ones included. */
  String reportDigest(int slot) {
    return java.util.HexFormat.of().formatHex(reportDigests[slot]);
  }

  /** The schema objects the seeder drops and recreates. */
  record Schema(
      List<String> tables,
      List<String[]> foreignKeys,
      List<String[]> keys,
      List<String[]> indexes) {}

  static Schema schema(Database db) throws SQLException {
    List<String> tables = new ArrayList<>();
    for (List<String> row :
        db.query(
            "SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename <> '"
                + FLYWAY
                + "' ORDER BY tablename")) {
      tables.add(row.get(0));
    }
    String constraints =
        "SELECT c.conrelid::regclass::text, c.conname, pg_get_constraintdef(c.oid)"
            + " FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid"
            + " WHERE t.relnamespace = 'public'::regnamespace AND t.relname <> '"
            + FLYWAY
            + "' AND c.contype IN (%s) ORDER BY 1, 2";
    List<String[]> foreignKeys = new ArrayList<>();
    for (List<String> row : db.query(constraints.formatted("'f'"))) {
      foreignKeys.add(row.toArray(String[]::new));
    }
    List<String[]> keys = new ArrayList<>();
    for (List<String> row : db.query(constraints.formatted("'p', 'u'"))) {
      keys.add(row.toArray(String[]::new));
    }
    List<String[]> indexes = new ArrayList<>();
    for (List<String> row :
        db.query(
            "SELECT t.relname, i.indexrelid::regclass::text, pg_get_indexdef(i.indexrelid)"
                + " FROM pg_index i JOIN pg_class t ON t.oid = i.indrelid"
                + " WHERE t.relnamespace = 'public'::regnamespace AND t.relname <> '"
                + FLYWAY
                + "' AND NOT EXISTS (SELECT 1 FROM pg_constraint c WHERE c.conindid = i.indexrelid"
                + " AND c.contype IN ('p', 'u', 'x')) ORDER BY 1, 2")) {
      indexes.add(row.toArray(String[]::new));
    }
    return new Schema(tables, foreignKeys, keys, indexes);
  }

  /** The tables, their row counts and the time it took. */
  record Result(Map<String, Long> rows, Duration load, Duration rebuild) {}

  /**
   * Replaces the content of every catalogue table with the data set.
   *
   * @param deadline when seeding must be finished (EC-3)
   * @return what was written
   * @throws Exception if seeding fails or misses the deadline
   */
  Result seed(Instant deadline) throws Exception {
    Schema schema = schema(db);
    Set<String> unknown = new LinkedHashSet<>(schema.tables());
    unknown.removeAll(COLUMNS.keySet());
    try (Connection c = db.connect();
        Statement s = c.createStatement()) {
      for (String[] fk : schema.foreignKeys()) {
        s.execute("ALTER TABLE " + fk[0] + " DROP CONSTRAINT " + quote(fk[1]));
      }
      for (String[] key : schema.keys()) {
        s.execute("ALTER TABLE " + key[0] + " DROP CONSTRAINT " + quote(key[1]));
      }
      for (String[] index : schema.indexes()) {
        s.execute("DROP INDEX " + index[1]);
      }
      // Tables of later migrations the seeder does not know stay empty; AC-5 shows if ingest or
      // publication writes into them
      for (String table : unknown) {
        s.execute("TRUNCATE " + table);
      }
      for (String table : STREAMS.keySet()) {
        s.execute("TRUNCATE " + table);
      }
    }
    Instant started = Instant.now();
    int sessions = 0;
    for (String table : COLUMNS.keySet()) {
      sessions += STREAMS.getOrDefault(table, 1);
    }
    ExecutorService writers = Executors.newFixedThreadPool(sessions);
    List<Future<?>> writing = new ArrayList<>();
    for (String table : COLUMNS.keySet()) {
      BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(16);
      queues.put(table, queue);
      rowCounts.put(table, new long[1]);
      int streams = STREAMS.getOrDefault(table, 1);
      for (int i = 0; i < streams; i++) {
        writing.add(writers.submit(() -> write(table, queue, streams == 1)));
      }
    }
    try {
      produce(deadline);
    } finally {
      for (Map.Entry<String, BlockingQueue<byte[]>> e : queues.entrySet()) {
        for (int i = 0; i < STREAMS.getOrDefault(e.getKey(), 1); i++) {
          offer(e.getValue(), POISON);
        }
      }
      writers.shutdown();
    }
    for (Future<?> f : writing) {
      f.get();
    }
    Exception failed = failure.get();
    if (failed != null) {
      throw failed;
    }
    Duration load = Duration.between(started, Instant.now());
    Progress.log(
        "seeding", "rows written in " + load.toSeconds() + " s; rebuilding keys and indexes");
    Instant rebuilding = Instant.now();
    rebuild(schema, deadline);
    Duration rebuild = Duration.between(rebuilding, Instant.now());
    Map<String, Long> rows = new LinkedHashMap<>();
    rowCounts.forEach((table, count) -> rows.put(table, count[0]));
    return new Result(rows, load, rebuild);
  }

  private static String quote(String name) {
    return "\"" + name.replace("\"", "\"\"") + "\"";
  }

  // --- writing ---

  @SuppressWarnings("ReferenceEquality") // POISON is compared as the marker object itself
  private void write(String table, BlockingQueue<byte[]> queue, boolean freeze) {
    boolean draining = false;
    try (Connection c = db.connect()) {
      c.setAutoCommit(false);
      if (freeze) {
        try (Statement s = c.createStatement()) {
          s.execute("TRUNCATE " + table);
        }
      }
      CopyIn copy =
          c.unwrap(PGConnection.class)
              .getCopyAPI()
              .copyIn(
                  "COPY "
                      + table
                      + " ("
                      + COLUMNS.get(table)
                      + ") FROM STDIN (FORMAT binary"
                      + (freeze ? ", FREEZE)" : ")"));
      copy.writeToCopy(BinaryCopy.HEADER, 0, BinaryCopy.HEADER.length);
      while (true) {
        byte[] chunk = queue.take();
        if (chunk == POISON) {
          break;
        }
        copy.writeToCopy(chunk, 0, chunk.length);
      }
      copy.writeToCopy(BinaryCopy.TRAILER, 0, BinaryCopy.TRAILER.length);
      copy.endCopy();
      c.commit();
    } catch (Exception e) {
      failure.compareAndSet(null, new IllegalStateException("COPY into " + table + " failed", e));
      draining = true;
    }
    // After a failure the producers must never block on this table's queue
    while (draining) {
      try {
        if (queue.take() == POISON) {
          draining = false;
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private void offer(BlockingQueue<byte[]> queue, byte[] chunk) {
    try {
      queue.put(chunk);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    }
  }

  /** The per-table buffers of one producer. */
  private final class Batch {
    private final Map<String, BinaryCopy> buffers = new LinkedHashMap<>();

    BinaryCopy to(String table) {
      BinaryCopy buffer = buffers.computeIfAbsent(table, t -> new BinaryCopy());
      if (buffer.size() >= CHUNK) {
        flush(table, buffer);
        return Objects.requireNonNull(buffers.get(table));
      }
      return buffer;
    }

    private void flush(String table, BinaryCopy buffer) {
      if (failure.get() != null) {
        throw new IllegalStateException("seeding failed", failure.get());
      }
      long[] counter = Objects.requireNonNull(rowCounts.get(table));
      synchronized (counter) {
        counter[0] += buffer.rows();
      }
      BinaryCopy fresh = new BinaryCopy();
      buffers.put(table, fresh);
      offer(Objects.requireNonNull(queues.get(table)), buffer.take());
    }

    void flushAll() {
      for (Map.Entry<String, BinaryCopy> e : new ArrayList<>(buffers.entrySet())) {
        if (e.getValue().rows() > 0) {
          flush(e.getKey(), e.getValue());
        }
      }
    }
  }

  // --- producing ---

  private void produce(Instant deadline) throws Exception {
    Batch documents = new Batch();
    for (int d = 0; d < data.config().definitions(); d++) {
      definition(documents, d);
    }
    for (int i = 0; i < data.config().profiles(); i++) {
      profile(documents, data.profile(i));
    }
    documents.flushAll();
    int issuers = data.config().issuers();
    AtomicLongArray first = new AtomicLongArray(issuers);
    AtomicLongArray last = new AtomicLongArray(issuers);
    AtomicLongArray ids = new AtomicLongArray(issuers);
    for (int i = 0; i < issuers; i++) {
      first.set(i, Long.MAX_VALUE);
      last.set(i, -1);
    }
    ExecutorService pool = Executors.newFixedThreadPool(workers);
    List<Future<?>> done = new ArrayList<>();
    int stripe = 1000;
    for (int w = 0; w < workers; w++) {
      int worker = w;
      done.add(
          pool.submit(() -> {
            Batch batch = new Batch();
            int slots = data.config().slots();
            for (int start = worker * stripe; start < slots; start += workers * stripe) {
              if (Instant.now().isAfter(deadline)) {
                throw new IllegalStateException("seeding did not finish within its time limit");
              }
              for (int j = start; j < Math.min(slots, start + stripe); j++) {
                DataSet.Slot slot = data.slot(j);
                report(batch, slot);
                if (!slot.deleted()) {
                  int issuer = slot.issuer();
                  first.accumulateAndGet(issuer, j, Math::min);
                  last.accumulateAndGet(issuer, j, Math::max);
                  if (!slot.variant()) {
                    ids.incrementAndGet(issuer);
                  }
                }
              }
            }
            batch.flushAll();
            return null;
          }));
    }
    pool.shutdown();
    try {
      long total = data.config().slots();
      while (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
        long written = Objects.requireNonNull(rowCounts.get("report_entry"))[0];
        Progress.log("seeding", "about " + written + " of " + total + " reports written");
        if (failure.get() != null) {
          break;
        }
      }
      for (Future<?> f : done) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
    }
    Batch issuerRows = new Batch();
    for (int i = 0; i < issuers; i++) {
      if (last.get(i) < 0) {
        continue;
      }
      Instant from = DataSet.storedAt((int) first.get(i));
      Instant to = DataSet.storedAt((int) last.get(i));
      String issuer = data.issuerUri(i);
      String kid = data.key(i).kid();
      issuerRows.to("issuer_entry").row(4).text(issuer).time(from).time(to).int8(ids.get(i));
      issuerRows
          .to("issuer_kid")
          .row(5)
          .text(issuer)
          .text(sha256(kid))
          .text(kid)
          .time(from)
          .time(to);
    }
    issuerRows.flushAll();
  }

  private static String sha256(String text) {
    return Sha256.of(text.getBytes(StandardCharsets.UTF_8)).hex();
  }

  private static void provenance(
      Batch batch, String digest, String id, String type, Instant at, boolean ownedId) {
    batch.to("artifact_id").row(3).text(id).text(digest).time(at);
    batch
        .to("artifact_provenance")
        .row(4)
        .text(digest)
        .text(DataSet.PUBLISHER_SUB)
        .text(DataSet.PUBLISHER_LABEL)
        .time(at);
    batch
        .to("artifact_id_provenance")
        .row(5)
        .text(id)
        .text(digest)
        .text(DataSet.PUBLISHER_SUB)
        .text(DataSet.PUBLISHER_LABEL)
        .time(at);
    if (ownedId) {
      batch.to("held_id").row(4).text(id).text(type).text(DataSet.PUBLISHER_SUB).time(at);
    }
  }

  private static void artifact(
      Batch batch, String digest, String type, String media, byte[] bytes, Instant at) {
    batch
        .to("artifact")
        .row(7)
        .text(digest)
        .text(type)
        .text(media)
        .int8(bytes.length)
        .time(at)
        .text("database")
        .bytea(bytes);
  }

  private void definition(Batch batch, int d) {
    byte[] bytes = data.definitionDocument(d).getBytes(StandardCharsets.UTF_8);
    String digest = data.definitionDigest(d);
    Instant at = data.definitionStoredAt(d);
    String id = DataSet.definitionId(d);
    artifact(batch, digest, "definition", DOCUMENT_MEDIA_TYPE, bytes, at);
    provenance(batch, digest, id, "definition", at, true);
    batch
        .to("published_version")
        .row(7)
        .text(digest)
        .text(id)
        .text("1")
        .text("definition")
        .text("Check 1")
        .text("test")
        .nul();
  }

  private void profile(Batch batch, DataSet.Profile p) {
    Instant at = p.storedAt();
    Instant withdrawn = p.withdrawn() ? at.plus(WITHDRAWN_AFTER) : null;
    artifact(batch, p.digest(), "profile", DOCUMENT_MEDIA_TYPE, p.bytes(), at);
    provenance(batch, p.digest(), p.id(), "profile", at, true);
    batch
        .to("published_version")
        .row(7)
        .text(p.digest())
        .text(p.id())
        .text("1")
        .text("profile")
        .text("Profile 1")
        .nul()
        .text(p.purpose());
    batch
        .to("profile_entry")
        .row(8)
        .text(p.digest())
        .time(at)
        .text(p.id())
        .text("1")
        .text("Profile 1")
        .text(p.purpose())
        .text(IndexedStatement.key(p.purpose()))
        .time(withdrawn);
    Map<String, Integer> refs = new LinkedHashMap<>();
    int[] statements = p.statements();
    for (int r = 0; r < statements.length; r++) {
      DataSet.StatementKeys s = data.keys(statements[r]);
      batch
          .to("profile_requirement")
          .row(4)
          .text(p.digest())
          .int4(r)
          .text("q" + r)
          .text(s.statementKey());
      refs.putIfAbsent(s.refKey(), r);
    }
    for (Map.Entry<String, Integer> e : refs.entrySet()) {
      DataSet.StatementKeys k = data.keys(statements[e.getValue()]);
      IndexedStatement s = k.statement();
      batch
          .to("profile_definition")
          .row(9)
          .text(p.digest())
          .text(e.getKey())
          .text(k.definitionKey())
          .time(at)
          .int4(e.getValue())
          .text(s.definitionId())
          .text(s.algorithm())
          .text(s.digest())
          .time(withdrawn);
    }
    if (withdrawn != null) {
      batch.to("artifact_withdrawal").row(2).text(p.digest()).time(withdrawn);
    }
  }

  /** SHA-256 (hex) of the payload after JCS, as ingest computes it. */
  static String payloadJcs(byte[] payload) {
    Validation<JsonValue> tree = OffJson.parse(payload);
    if (!tree.isValid()) {
      throw new IllegalStateException("payload is not strict JSON: " + tree.violations());
    }
    Validation<byte[]> canonical = Jcs.write(tree.value());
    if (!canonical.isValid()) {
      throw new IllegalStateException("payload cannot be canonicalised");
    }
    return Sha256.of(canonical.value()).hex();
  }

  /** The series key of an issuer + id: SHA-256 of issuer, NUL, id (PROJ-7). */
  static String series(String issuer, String id) {
    return IndexedStatement.key(issuer, id);
  }

  private void report(Batch batch, DataSet.Slot slot) {
    byte[] payload = data.payload(slot);
    byte[] jws = PerfKeys.sign(data.key(slot.issuer()), payload);
    Sha256 sha = Sha256.of(jws);
    reportDigests[slot.slot()] = java.util.HexFormat.of().parseHex(sha.hex());
    String digest = sha.hex();
    Instant at = slot.storedAt();
    if (slot.deleted()) {
      int n = slot.slot() / data.config().deleteEvery();
      batch
          .to("artifact_tombstone")
          .row(4)
          .text(digest)
          .text("report")
          .time(at.plus(DELETED_AFTER))
          .text(DataSet.REASONS.get(n % DataSet.REASONS.size()));
      return;
    }
    String issuer = data.issuerUri(slot.issuer());
    String kid = data.key(slot.issuer()).kid();
    Instant withdrawn = slot.withdrawn() ? at.plus(WITHDRAWN_AFTER) : null;
    artifact(batch, digest, "report", REPORT_MEDIA_TYPE, jws, at);
    batch.to("artifact_id").row(3).text(slot.id()).text(digest).time(at);
    batch
        .to("artifact_provenance")
        .row(4)
        .text(digest)
        .text(DataSet.PUBLISHER_SUB)
        .text(DataSet.PUBLISHER_LABEL)
        .time(at);
    batch
        .to("artifact_id_provenance")
        .row(5)
        .text(slot.id())
        .text(digest)
        .text(DataSet.PUBLISHER_SUB)
        .text(DataSet.PUBLISHER_LABEL)
        .time(at);
    if (!slot.variant()) {
      batch.to("held_id").row(4).text(slot.id()).text("report").nul().time(at);
    }
    batch
        .to("report")
        .row(7)
        .text(digest)
        .text(slot.id())
        .text(issuer)
        .text(kid)
        .text(series(issuer, slot.id()))
        // The payload is written in JCS form (DataSetTest): its digest is the digest after JCS
        .text(Sha256.of(payload).hex())
        .time(at);
    DataSet.Subject s = slot.subject();
    batch
        .to("report_entry")
        .row(18)
        .text(digest)
        .time(at)
        .text(issuer)
        .text(s.assetId())
        .text(IndexedStatement.key(s.assetId()))
        .text(s.representationId())
        .text(IndexedStatement.key(s.representationId()))
        .text(s.snapshotId())
        .text(IndexedStatement.key(s.snapshotId()))
        .text(s.digestKind())
        .text("sha-256")
        .text(s.digest())
        .time(slot.issuedAt())
        .time(slot.issuedAt())
        .time(slot.validUntil())
        .time(slot.issuedAt().minusSeconds(60))
        .int4(slot.statements().length)
        .time(withdrawn);
    int[] statements = slot.statements();
    for (int r = 0; r < statements.length; r++) {
      DataSet.StatementKeys k = data.keys(statements[r]);
      IndexedStatement st = k.statement();
      batch
          .to("report_statement")
          .row(12)
          .text(digest)
          .text(k.statementKey())
          .text(k.refKey())
          .text(k.definitionKey())
          .text(k.parametersKey())
          .time(at)
          .int4(r)
          .text(st.definitionId())
          .text(st.algorithm())
          .text(st.digest())
          .text(st.parameters())
          .time(withdrawn);
    }
    if (withdrawn != null) {
      batch.to("artifact_withdrawal").row(2).text(digest).time(withdrawn);
    }
  }

  // --- rebuilding ---

  private void rebuild(Schema schema, Instant deadline) throws Exception {
    int parallel = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
    // Primary and unique keys: one task per table (ALTER TABLE locks the table)
    Map<String, List<String>> keysByTable = new LinkedHashMap<>();
    for (String[] key : schema.keys()) {
      keysByTable
          .computeIfAbsent(key[0], t -> new ArrayList<>())
          .add("ALTER TABLE " + key[0] + " ADD CONSTRAINT " + quote(key[1]) + " " + key[2]);
    }
    runAll("keys", new ArrayList<>(keysByTable.values()), parallel, deadline);
    // Indexes: each on its own, several on one table at once
    List<List<String>> indexes = new ArrayList<>();
    for (String[] index : schema.indexes()) {
      indexes.add(List.of(index[2]));
    }
    runAll("indexes", indexes, parallel, deadline);
    // Foreign keys: validated by one join each, one task per referencing table
    Map<String, List<String>> fksByTable = new LinkedHashMap<>();
    for (String[] fk : schema.foreignKeys()) {
      fksByTable
          .computeIfAbsent(fk[0], t -> new ArrayList<>())
          .add("ALTER TABLE " + fk[0] + " ADD CONSTRAINT " + quote(fk[1]) + " " + fk[2]);
    }
    runAll("foreign keys", new ArrayList<>(fksByTable.values()), 1, deadline);
    List<List<String>> analyse = new ArrayList<>();
    for (String table : schema.tables()) {
      // A table loaded without FREEZE is vacuumed, so that index-only scans need no heap visits
      analyse.add(List.of((STREAMS.containsKey(table) ? "VACUUM (ANALYZE) " : "ANALYZE ") + table));
    }
    runAll("analyse", analyse, parallel, deadline);
  }

  private void runAll(String what, List<List<String>> tasks, int parallel, Instant deadline)
      throws Exception {
    Instant started = Instant.now();
    ExecutorService pool = Executors.newFixedThreadPool(parallel);
    List<Future<?>> done = new ArrayList<>();
    for (List<String> statements : tasks) {
      done.add(
          pool.submit(() -> {
            try (Connection c = db.connect();
                Statement s = c.createStatement()) {
              // Session settings of the seeding connection only; the server keeps its settings
              s.execute("SET maintenance_work_mem = '512MB'");
              s.execute("SET max_parallel_maintenance_workers = 2");
              long left = Duration.between(Instant.now(), deadline).toMillis();
              s.execute("SET statement_timeout = " + Math.max(1000, left));
              for (String sql : statements) {
                s.execute(sql);
              }
            }
            return null;
          }));
    }
    pool.shutdown();
    try {
      for (Future<?> f : done) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
    }
    Progress.log("seeding", what + " rebuilt in " + Progress.seconds(started) + " s");
  }
}
