package org.openfitnessframework.off.catalogue.index;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * Indexes the reports and profiles that have no index rows yet (PROJ-8 AC-3): those stored before
 * the search indexes existed. Run by {@code ofc migrate} right after the SQL migrations, never at
 * {@code serve} start. Each document is read from its stored bytes with off-core and indexed by the
 * same code as a live store, so the result is the same. Idempotent: it walks the report and version
 * keys in pages of {@value #BATCH} and indexes, in one transaction per page, the documents that
 * have no index rows.
 */
public final class IndexBackfill {

  /** Documents per transaction. */
  static final int BATCH = 500;

  private IndexBackfill() {}

  /**
   * How many documents a run indexed.
   *
   * @param reports the number of reports
   * @param profiles the number of profiles
   */
  public record Result(int reports, int profiles) {}

  /**
   * Indexes every report and profile without index rows.
   *
   * @param dataSource the migrated catalogue database
   * @return how many were indexed
   * @throws IllegalStateException if a stored document cannot be read by off-core any more
   */
  public static Result run(DataSource dataSource) {
    Jdbi jdbi = Jdbis.create(Objects.requireNonNull(dataSource, "dataSource"));
    int reports = 0;
    String after = "";
    while (true) {
      String from = after;
      List<StoredReport> batch = new ArrayList<>();
      List<String> scanned =
          jdbi.withHandle(handle ->
              handle
                  .createQuery(IndexQueries.NEXT_REPORTS)
                  .bind(0, from)
                  .bind(1, BATCH)
                  .map((rs, ctx) -> {
                    String digest = rs.getString("digest");
                    byte[] content = rs.getBytes("content");
                    if (content != null) {
                      batch.add(
                          new StoredReport(
                              new Sha256(digest),
                              rs.getObject("ingested_at", OffsetDateTime.class),
                              content));
                    }
                    return digest;
                  })
                  .list());
      if (scanned.isEmpty()) {
        break;
      }
      if (!batch.isEmpty()) {
        reports += jdbi.inTransaction(handle -> indexReports(handle, batch));
      }
      after = scanned.get(scanned.size() - 1);
    }
    int profiles = 0;
    after = "";
    while (true) {
      String from = after;
      List<StoredProfile> batch = new ArrayList<>();
      List<String> scanned =
          jdbi.withHandle(handle ->
              handle
                  .createQuery(IndexQueries.NEXT_PROFILES)
                  .bind(0, from)
                  .bind(1, BATCH)
                  .map((rs, ctx) -> {
                    String digest = rs.getString("digest");
                    byte[] content = rs.getBytes("content");
                    if (content != null) {
                      batch.add(new StoredProfile(new Sha256(digest), content));
                    }
                    return digest;
                  })
                  .list());
      if (scanned.isEmpty()) {
        break;
      }
      if (!batch.isEmpty()) {
        profiles += jdbi.inTransaction(handle -> indexProfiles(handle, batch));
      }
      after = scanned.get(scanned.size() - 1);
    }
    return new Result(reports, profiles);
  }

  /** A stored report without index rows. */
  private static final class StoredReport {
    private final Sha256 digest;
    private final OffsetDateTime storedAt;
    private final byte[] jws;

    StoredReport(Sha256 digest, OffsetDateTime storedAt, byte[] jws) {
      this.digest = digest;
      this.storedAt = storedAt;
      this.jws = jws;
    }

    Sha256 digest() {
      return digest;
    }

    OffsetDateTime storedAt() {
      return storedAt;
    }

    byte[] jws() {
      return jws;
    }
  }

  /** A stored profile without index rows. */
  private static final class StoredProfile {
    private final Sha256 digest;
    private final byte[] json;

    StoredProfile(Sha256 digest, byte[] json) {
      this.digest = digest;
      this.json = json;
    }

    Sha256 digest() {
      return digest;
    }

    byte[] json() {
      return json;
    }
  }

  private static int indexReports(Handle handle, List<StoredReport> batch) {
    int indexed = 0;
    for (StoredReport report : batch) {
      FitnessReportCredential credential = credential(report);
      if (ReportIndex.index(handle, report.digest(), report.storedAt().toInstant(), credential)) {
        indexed++;
      }
    }
    return indexed;
  }

  private static int indexProfiles(Handle handle, List<StoredProfile> batch) {
    int indexed = 0;
    for (StoredProfile profile : batch) {
      Validation<FitnessProfile> read = FitnessProfile.read(profile.json());
      if (!read.isValid()) {
        throw new IllegalStateException(
            "The stored profile " + profile.digest() + " cannot be read by off-core.");
      }
      if (ProfileIndex.index(handle, profile.digest(), read.value())) {
        indexed++;
      }
    }
    return indexed;
  }

  /** The credential of a stored compact JWS: its payload, read by off-core. */
  private static FitnessReportCredential credential(StoredReport report) {
    String jws = new String(report.jws(), StandardCharsets.US_ASCII);
    String[] parts = jws.split("\\.", -1);
    @Nullable Validation<FitnessReportCredential> read;
    try {
      read =
          parts.length == 3
              ? FitnessReportCredential.read(Base64.getUrlDecoder().decode(parts[1]))
              : null;
    } catch (IllegalArgumentException e) {
      read = null;
    }
    if (read == null || !read.isValid()) {
      throw new IllegalStateException(
          "The stored report " + report.digest() + " cannot be read by off-core.");
    }
    return read.value();
  }
}
