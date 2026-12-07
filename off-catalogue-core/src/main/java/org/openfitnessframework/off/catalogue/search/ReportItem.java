package org.openfitnessframework.off.catalogue.search;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * One report of a search (PROJ-8 AC-10): the indexed fields and the statements of its records,
 * never an outcome, value or execution status.
 *
 * @param digest the report digest
 * @param id the credential {@code id}
 * @param issuer the credential {@code issuer}
 * @param kid the {@code kid} of the protected header
 * @param equivocation whether another report of the same issuer and id has another payload
 * @param subject the subject binding
 * @param issuedAt the report's {@code issuedAt}
 * @param validFrom the credential's {@code validFrom}
 * @param validUntil the credential's {@code validUntil}, or null
 * @param assessmentEndedAt the assessment's {@code endedAt}
 * @param statements the first {@link ReportSearch#MAX_STATEMENTS} distinct statements
 * @param statementsTruncated whether the report has more distinct statements
 * @param matches the indexes of the searched statements (requirements of a profile, statements of a
 *     {@code POST} body) the report has matching records for, ascending; empty without them
 * @param withdrawnAt when the report was withdrawn from search (PROJ-12), or null
 */
public record ReportItem(
    Sha256 digest,
    String id,
    String issuer,
    String kid,
    boolean equivocation,
    Subject subject,
    Instant issuedAt,
    Instant validFrom,
    @Nullable Instant validUntil,
    Instant assessmentEndedAt,
    List<IndexedStatement> statements,
    boolean statementsTruncated,
    List<Integer> matches,
    @Nullable Instant withdrawnAt) {

  /** Copies the lists. */
  public ReportItem {
    statements = List.copyOf(statements);
    matches = List.copyOf(matches);
  }

  /**
   * The subject binding of a report.
   *
   * @param assetId the {@code assetId}
   * @param representationId the {@code representationId}
   * @param snapshotId the {@code snapshotId}
   * @param digestKind {@code content} or {@code manifest}
   * @param digestAlgorithm the digest algorithm
   * @param digest the digest value
   */
  public record Subject(
      String assetId,
      String representationId,
      String snapshotId,
      String digestKind,
      String digestAlgorithm,
      String digest) {}
}
