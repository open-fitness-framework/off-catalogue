package org.openfitnessframework.off.catalogue.ingest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.index.ReportIndex;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * The report rows (PROJ-7): written inside the store's transaction, read for the metadata. An
 * equivocation is computed from the payload digests of one issuer + id, never stored.
 */
public final class ReportRecords {

  /** The most variant digests named in one {@code report.equivocation} log line. */
  static final int MAX_LOGGED_VARIANTS = 100;

  private final Jdbi jdbi;

  /**
   * Creates the records.
   *
   * @param dataSource the catalogue database (migrated)
   */
  public ReportRecords(DataSource dataSource) {
    this.jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
  }

  /**
   * The report object of a digest.
   *
   * @param digest the digest
   * @return the report object, or empty if the digest is not a stored report
   */
  public Optional<ReportInfo> find(Sha256 digest) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ReportQueries.FIND_BY_DIGEST)
            .bind(0, digest.hex())
            .map((rs, ctx) ->
                new ReportInfo(
                    rs.getString("id"),
                    rs.getString("issuer"),
                    rs.getString("kid"),
                    rs.getBoolean("equivocation")))
            .findOne());
  }

  /** A report row to write. */
  record Row(
      Sha256 digest,
      String id,
      String issuer,
      String kid,
      String payloadJcs,
      Instant ingestedAt,
      FitnessReportCredential credential) {}

  /**
   * Writes the row unless the digest has one already, and records a new row in the issuer directory
   * (PROJ-9) and the search index (PROJ-8); runs inside the store's transaction.
   *
   * @param handle the transaction
   * @param row the row
   * @return the variants of the series if the new row makes it an equivocation (this row has
   *     another payload than an earlier one), otherwise empty
   */
  static List<String> insert(Handle handle, Row row) {
    String series = series(row.issuer(), row.id());
    // Two ingests of one issuer + id wait for each other: the second sees the first
    handle
        .createQuery(ReportQueries.LOCK_SERIES)
        .bind(0, lockKey(series))
        .mapTo(Integer.class)
        .one();
    int inserted =
        handle
            .createUpdate(ReportQueries.INSERT_REPORT)
            .bind(0, row.digest().hex())
            .bind(1, row.id())
            .bind(2, row.issuer())
            .bind(3, row.kid())
            .bind(4, series)
            .bind(5, row.payloadJcs())
            .bind(6, OffsetDateTime.ofInstant(row.ingestedAt(), ZoneOffset.UTC))
            .execute();
    if (inserted == 0) {
      return List.of();
    }
    // PROJ-9: the issuer directory changes with every new report row, in the same transaction
    IssuerDirectory.recordReport(
        handle,
        new IssuerDirectory.StoredReport(
            row.digest(), row.issuer(), row.kid(), series, row.ingestedAt()));
    // PROJ-8: the search index of the new report, in the same transaction
    ReportIndex.index(handle, row.digest(), row.ingestedAt(), row.credential());
    boolean other =
        handle
            .createQuery(ReportQueries.OTHER_PAYLOAD)
            .bind(0, series)
            .bind(1, row.payloadJcs())
            .mapTo(Boolean.class)
            .one();
    if (!other) {
      return List.of();
    }
    return handle
        .createQuery(ReportQueries.VARIANTS)
        .bind(0, series)
        .bind(1, MAX_LOGGED_VARIANTS)
        .mapTo(String.class)
        .list();
  }

  /**
   * The series key of an issuer + id: SHA-256 (hex) of the issuer, a NUL character and the id.
   *
   * @param issuer the issuer
   * @param id the id
   * @return 64 lowercase hex characters
   */
  static String series(String issuer, String id) {
    MessageDigest md = Sha256.newMessageDigest();
    md.update(issuer.getBytes(StandardCharsets.UTF_8));
    md.update((byte) 0);
    md.update(id.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(md.digest());
  }

  /** The advisory lock key of a series: its first 64 bits. */
  static long lockKey(String series) {
    return Long.parseUnsignedLong(series.substring(0, 16), 16);
  }
}
