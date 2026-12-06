package org.openfitnessframework.off.catalogue.ingest;

/**
 * The SQL of the report table, in one place so that the {@code EXPLAIN} tests run exactly these
 * statements.
 */
final class ReportQueries {

  private ReportQueries() {}

  /** Serialises the ingests of one issuer + id until the transaction ends. */
  static final String LOCK_SERIES = "SELECT 1 FROM pg_advisory_xact_lock(?)";

  static final String INSERT_REPORT =
      "INSERT INTO report (digest, id, issuer, kid, series, payload_jcs, ingested_at)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (digest) DO NOTHING";

  /** Whether the series holds a report with another payload. */
  static final String OTHER_PAYLOAD =
      "SELECT EXISTS (SELECT 1 FROM report WHERE series = ? AND payload_jcs <> ?)";

  /** The digests of the variants of a series. */
  static final String VARIANTS =
      "SELECT digest FROM report WHERE series = ? ORDER BY series, payload_jcs, digest LIMIT ?";

  /** The report object of a digest, with the equivocation computed from its series. */
  static final String FIND_BY_DIGEST =
      "SELECT r.id, r.issuer, r.kid, EXISTS (SELECT 1 FROM report o"
          + " WHERE o.series = r.series AND o.payload_jcs <> r.payload_jcs) AS equivocation"
          + " FROM report r WHERE r.digest = ?";
}
