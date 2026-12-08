package org.openfitnessframework.off.catalogue.e2e.perf;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Brings the seeded database to rest before the measurements (AC-21), as a catalogue in service
 * would be: every seeded table vacuumed and analysed, no autovacuum worker running, the load
 * written to disk by a checkpoint, and every seeded table, its TOAST table and their indexes read
 * into memory once.
 *
 * <p>Right after seeding, PostgreSQL still writes the load in the background (the checkpoint,
 * autovacuum on the new tables), and nothing the random searches read is cached. On a runner whose
 * disk is slow after the load, the shapes measured first waited for those writes and reads: two of
 * seven runs on GitHub in December 2026 failed {@code assetId} that way, and passed on a re-run.
 */
final class AtRest {

  /** The step's name in the progress lines, the summary and failures. */
  static final String STEP = "AC-21 database at rest";

  /** AC-21: the step must finish within this time. */
  static final Duration LIMIT = Duration.ofMinutes(10);

  private static final Duration POLL = Duration.ofSeconds(1);

  /**
   * A relation read into memory.
   *
   * @param oid its object id
   * @param name its name, for the progress lines
   * @param bytes the size of its main fork
   */
  record Relation(long oid, String name, long bytes) {}

  /**
   * What the step did.
   *
   * @param tables the tables vacuumed and analysed
   * @param vacuum the time of {@code VACUUM (ANALYZE)}
   * @param autovacuumWait the time until no autovacuum worker ran
   * @param checkpoint the time of the checkpoint
   * @param relations the tables, TOAST tables and indexes read into memory
   * @param bytes how much was read into memory
   * @param prewarm the time of reading
   */
  record Result(
      int tables,
      Duration vacuum,
      Duration autovacuumWait,
      Duration checkpoint,
      int relations,
      long bytes,
      Duration prewarm) {}

  private AtRest() {}

  /**
   * Brings the database to rest.
   *
   * @param db the test environment's database
   * @param tables the seeded tables
   * @param parallel how many tables are vacuumed at once
   * @param deadline when the step must be finished
   * @return what was done
   * @throws Exception if a part fails or misses the deadline
   */
  static Result bring(Database db, List<String> tables, int parallel, Instant deadline)
      throws Exception {
    Instant started = Instant.now();
    vacuum(db, tables, parallel, deadline);
    Duration vacuum = Duration.between(started, Instant.now());
    Progress.log(
        STEP, "vacuumed and analysed " + tables.size() + " tables in " + vacuum.toSeconds() + " s");

    started = Instant.now();
    waitForAutovacuum(db, deadline);
    Duration autovacuumWait = Duration.between(started, Instant.now());
    Progress.log(STEP, "no autovacuum worker after " + autovacuumWait.toSeconds() + " s");

    started = Instant.now();
    try (Connection c = connect(db, deadline);
        Statement s = c.createStatement()) {
      s.execute("CHECKPOINT");
    }
    Duration checkpoint = Duration.between(started, Instant.now());
    Progress.log(STEP, "checkpoint in " + checkpoint.toSeconds() + " s");

    started = Instant.now();
    List<Relation> relations;
    long bytes = 0;
    try (Connection c = connect(db, deadline);
        Statement s = c.createStatement()) {
      s.execute("CREATE EXTENSION IF NOT EXISTS pg_prewarm");
      relations = largestFirst(relations(s, tables));
      long blockSize = blockSize(s);
      for (Relation relation : relations) {
        setTimeout(s, deadline);
        try (ResultSet rs =
            s.executeQuery("SELECT pg_prewarm(" + relation.oid() + "::oid::regclass, 'read')")) {
          rs.next();
          bytes += rs.getLong(1) * blockSize;
        }
      }
    }
    Duration prewarm = Duration.between(started, Instant.now());
    Progress.log(
        STEP,
        String.format(
            Locale.ROOT,
            "read %d relations (%.1f GB) into memory in %d s",
            relations.size(),
            bytes / 1e9,
            prewarm.toSeconds()));
    return new Result(
        tables.size(), vacuum, autovacuumWait, checkpoint, relations.size(), bytes, prewarm);
  }

  /**
   * The order of reading: largest first. If the machine cannot keep everything in memory, the
   * relations read last stay, and those are the indexes and small tables every search reads
   * (EC-10).
   */
  static List<Relation> largestFirst(List<Relation> relations) {
    List<Relation> sorted = new ArrayList<>(relations);
    sorted.sort(Comparator.comparingLong(Relation::bytes).reversed().thenComparing(Relation::name));
    return sorted;
  }

  /** The tables as an SQL list of string literals. */
  static String inList(List<String> tables) {
    List<String> literals = new ArrayList<>();
    for (String table : tables) {
      literals.add("'" + table.replace("'", "''") + "'");
    }
    return String.join(", ", literals);
  }

  private static List<Relation> relations(Statement s, List<String> tables) throws SQLException {
    if (tables.isEmpty()) {
      return List.of();
    }
    String sql =
        "WITH t AS (SELECT c.oid, c.reltoastrelid FROM pg_class c"
            + " WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r'"
            + " AND c.relname IN ("
            + inList(tables)
            + ")), heap AS (SELECT oid FROM t UNION SELECT reltoastrelid FROM t"
            + " WHERE reltoastrelid <> 0)"
            + " SELECT r.oid, r.oid::regclass::text, pg_relation_size(r.oid)"
            + " FROM (SELECT oid FROM heap UNION SELECT i.indexrelid FROM pg_index i"
            + " WHERE i.indrelid IN (SELECT oid FROM heap)) r";
    List<Relation> relations = new ArrayList<>();
    try (ResultSet rs = s.executeQuery(sql)) {
      while (rs.next()) {
        relations.add(new Relation(rs.getLong(1), rs.getString(2), rs.getLong(3)));
      }
    }
    return relations;
  }

  private static long blockSize(Statement s) throws SQLException {
    try (ResultSet rs = s.executeQuery("SELECT current_setting('block_size')::bigint")) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static void vacuum(Database db, List<String> tables, int parallel, Instant deadline)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, parallel));
    List<Future<?>> done = new ArrayList<>();
    for (String table : tables) {
      done.add(
          pool.submit(() -> {
            try (Connection c = connect(db, deadline);
                Statement s = c.createStatement()) {
              s.execute("VACUUM (ANALYZE) " + table);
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
  }

  private static void waitForAutovacuum(Database db, Instant deadline) throws Exception {
    while (true) {
      List<List<String>> rows =
          db.query(
              "SELECT count(*) FROM pg_stat_activity WHERE backend_type = 'autovacuum worker'");
      if ("0".equals(rows.get(0).get(0))) {
        return;
      }
      if (Instant.now().isAfter(deadline)) {
        throw new PerfFailure(
            STEP,
            "autovacuum still ran "
                + LIMIT.toMinutes()
                + " min after seeding: "
                + rows.get(0).get(0)
                + " workers");
      }
      Thread.sleep(POLL.toMillis());
    }
  }

  /** A connection whose statements stop at the deadline. */
  private static Connection connect(Database db, Instant deadline) throws SQLException {
    Connection c = db.connect();
    try (Statement s = c.createStatement()) {
      setTimeout(s, deadline);
    } catch (SQLException e) {
      c.close();
      throw e;
    }
    return c;
  }

  private static void setTimeout(Statement s, Instant deadline) throws SQLException {
    long left = Duration.between(Instant.now(), deadline).toMillis();
    s.execute("SET statement_timeout = " + Math.max(1000, left));
  }
}
