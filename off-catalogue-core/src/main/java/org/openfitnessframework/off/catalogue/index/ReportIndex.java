package org.openfitnessframework.off.catalogue.index;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * Writes the search index of one report (PROJ-8 AC-1): its subject binding, issuer, times and the
 * distinct statements of its records. Runs inside the transaction that stores the report row
 * (PROJ-7), or in the backfill of {@code ofc migrate}; writes nothing if the digest is indexed.
 */
public final class ReportIndex {

  private ReportIndex() {}

  /**
   * Indexes a stored report.
   *
   * @param handle the transaction that stored the report row
   * @param digest the report digest
   * @param storedAt the storage time of the report row
   * @param credential the credential off-core read from the payload
   * @return true if rows were written, false if the digest was indexed already
   */
  public static boolean index(
      Handle handle, Sha256 digest, Instant storedAt, FitnessReportCredential credential) {
    Objects.requireNonNull(credential, "credential");
    Map<String, Numbered> statements = statements(credential.offReport().assertions());
    FitnessReport report = credential.offReport();
    AssetBinding subject = report.subject();
    OffsetDateTime at = utc(storedAt);
    int inserted =
        handle
            .createUpdate(IndexQueries.INSERT_REPORT_ENTRY)
            .bind(0, digest.hex())
            .bind(1, at)
            .bind(2, credential.issuer())
            .bind(3, subject.assetId())
            .bind(4, IndexedStatement.key(subject.assetId()))
            .bind(5, subject.representationId())
            .bind(6, IndexedStatement.key(subject.representationId()))
            .bind(7, subject.snapshotId())
            .bind(8, IndexedStatement.key(subject.snapshotId()))
            .bind(9, subject.digestKind().specName())
            .bind(10, subject.digest().algorithm())
            .bind(11, subject.digest().value())
            .bind(12, utc(report.issuedAt()))
            .bind(13, utc(credential.validFrom()))
            .bindByType(14, utcOrNull(credential.validUntil()), OffsetDateTime.class)
            .bind(15, utc(report.assessment().endedAt()))
            .bind(16, statements.size())
            .execute();
    if (inserted == 0) {
      return false;
    }
    if (!statements.isEmpty()) {
      PreparedBatch batch = handle.prepareBatch(IndexQueries.INSERT_REPORT_STATEMENT);
      for (Map.Entry<String, Numbered> e : statements.entrySet()) {
        IndexedStatement s = e.getValue().statement();
        batch
            .bind(0, digest.hex())
            .bind(1, e.getKey())
            .bind(2, s.refKey())
            .bind(3, s.definitionKey())
            .bind(4, s.parametersKey())
            .bind(5, at)
            .bind(6, e.getValue().position())
            .bind(7, s.definitionId())
            .bind(8, s.algorithm())
            .bind(9, s.digest())
            .bind(10, s.parameters())
            .add();
      }
      batch.execute();
    }
    return true;
  }

  /** A statement with the index of the first record that has it. */
  private record Numbered(IndexedStatement statement, int position) {}

  /** The distinct statements of the records, by statement key, in record order (EC-1). */
  private static Map<String, Numbered> statements(List<AssertionRecord> records) {
    Map<String, Numbered> statements = new LinkedHashMap<>();
    for (int i = 0; i < records.size(); i++) {
      AssertionRecord record = records.get(i);
      IndexedStatement statement =
          IndexedStatement.of(record.definition(), record.parameters())
              .orElseThrow(() ->
                  // off-core wrote the payload as JCS at ingest; its parameters are JCS-writable
                  new IllegalStateException("A record's parameters cannot be canonicalised."));
      statements.putIfAbsent(statement.statementKey(), new Numbered(statement, i));
    }
    return statements;
  }

  static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static @Nullable OffsetDateTime utcOrNull(@Nullable Instant instant) {
    return instant == null ? null : utc(instant);
  }
}
