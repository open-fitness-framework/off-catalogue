package org.openfitnessframework.off.catalogue.store;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Legal deletion of a digest by an operator (PROJ-12), and lifting it.
 *
 * <p>A deletion writes the tombstone and erases every database record of the digest in one
 * transaction, under the digest's lock: ids, versions, withdrawal, provenance, report row, search
 * rows, and its part in the issuer directory. Only the ownership of owned ids stays (a report id
 * without any digest left is erased). Then the bytes are removed from the blob store. If that
 * fails, the tombstone is already in place; running the deletion again completes it.
 */
public final class LegalDeletion {

  private static final Logger LOG = LoggerFactory.getLogger(LegalDeletion.class);

  private final Jdbi jdbi;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param dataSource the catalogue database (migrated)
   * @param clock the clock for the deletion time
   */
  public LegalDeletion(DataSource dataSource, Clock clock) {
    this.jdbi = Jdbi.create(Objects.requireNonNull(dataSource, "dataSource"));
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** A deletion or lift was refused; nothing changed. */
  public static final class RefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    RefusedException(String message) {
      super(message, null, false, false);
    }
  }

  /** The blob store failed after the tombstone was written; running the deletion again helps. */
  public static final class BytesNotRemovedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    @SuppressWarnings("serial") // an immutable record
    private final Tombstone tombstone;

    BytesNotRemovedException(Tombstone tombstone, BlobStoreUnavailableException cause) {
      super(cause.getMessage(), cause, false, false);
      this.tombstone = tombstone;
    }

    /**
     * The tombstone in place.
     *
     * @return the tombstone
     */
    public Tombstone tombstone() {
      return tombstone;
    }
  }

  /**
   * The result of a deletion.
   *
   * @param tombstone the tombstone (the first deletion's time and category on a repeated run)
   * @param alreadyDeleted true if the digest was deleted before; this run completed what was left
   */
  public record Outcome(Tombstone tombstone, boolean alreadyDeleted) {}

  /**
   * Deletes a digest for a legal reason, or completes an earlier deletion of it.
   *
   * @param digest the digest
   * @param reason the reason category
   * @param blobStore the blob store, with a credential that may delete every object version
   * @return the tombstone and whether it existed before
   * @throws RefusedException if the catalogue neither holds nor has deleted the digest
   * @throws BytesNotRemovedException if the blob store fails; the tombstone is in place
   */
  public Outcome delete(Sha256 digest, DeletionReason reason, BlobStore blobStore) {
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(blobStore, "blobStore");
    OffsetDateTime now =
        OffsetDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    Outcome outcome =
        jdbi.inTransaction(handle -> {
          ArtifactStore.lock(handle, digest);
          Optional<Tombstone> earlier = ArtifactStore.tombstone(handle, digest);
          Optional<Artifact> artifact = ArtifactStore.find(handle, digest);
          if (earlier.isEmpty() && artifact.isEmpty()) {
            throw new RefusedException("The catalogue does not hold the digest " + digest + ".");
          }
          if (earlier.isEmpty()) {
            handle
                .createUpdate(WithdrawalQueries.INSERT_TOMBSTONE)
                .bind(0, digest.hex())
                .bind(1, artifact.get().type().specName())
                .bind(2, now)
                .bind(3, reason.category())
                .execute();
          }
          if (artifact.isPresent()) {
            erase(handle, artifact.get());
          }
          Tombstone tombstone =
              ArtifactStore.tombstone(handle, digest)
                  .orElseThrow(() -> new IllegalStateException("Tombstone missing."));
          return new Outcome(tombstone, earlier.isPresent());
        });
    Tombstone tombstone = outcome.tombstone();
    if (outcome.alreadyDeleted()) {
      LOG.atInfo()
          .setMessage("artifact.deletion_completed")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", tombstone.type().specName())
          .addKeyValue("deletedAt", tombstone.deletedAt().toString())
          .addKeyValue("reason", tombstone.reason().category())
          .log();
    } else {
      LOG.atInfo()
          .setMessage("artifact.deleted")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", tombstone.type().specName())
          .addKeyValue("deletedAt", tombstone.deletedAt().toString())
          .addKeyValue("reason", tombstone.reason().category())
          .log();
    }
    if (!tombstone.type().inDatabase()) {
      try {
        blobStore.delete(digest);
      } catch (BlobStoreUnavailableException e) {
        LOG.atError()
            .setMessage("artifact.deletion_incomplete")
            .addKeyValue("digest", digest.toString())
            .addKeyValue("cause", e.getMessage())
            .log();
        throw new BytesNotRemovedException(tombstone, e);
      }
    }
    return outcome;
  }

  /** Erases every record of the digest; the caller holds its lock. */
  private static void erase(Handle handle, Artifact artifact) {
    String digest = artifact.digest().hex();
    Optional<ReportRow> report =
        artifact.type() == ArtifactType.REPORT
            ? handle
                .createQuery(WithdrawalQueries.REPORT_ROW)
                .bind(0, digest)
                .map((rs, ctx) ->
                    new ReportRow(
                        rs.getString("issuer"), rs.getString("kid"), rs.getString("series")))
                .findOne()
            : Optional.empty();
    if (report.isPresent()) {
      // Ingests of the same issuer + id wait, as they do for each other (PROJ-7)
      handle
          .createQuery(WithdrawalQueries.LOCK_SERIES)
          .bind(0, Long.parseUnsignedLong(report.get().series().substring(0, 16), 16))
          .mapTo(Integer.class)
          .one();
    }
    for (String sql : WithdrawalQueries.ERASE_DIGEST) {
      handle.createUpdate(sql).bind(0, digest).execute();
    }
    if (report.isPresent()) {
      ReportRow row = report.get();
      IssuerDirectory.forgetReport(handle, row.issuer(), row.kid(), row.series());
    }
    List<String> ids =
        handle
            .createQuery(WithdrawalQueries.ALL_IDS_OF_DIGEST)
            .bind(0, digest)
            .mapTo(String.class)
            .list();
    for (String id : ids) {
      handle
          .createUpdate(WithdrawalQueries.DELETE_ID_PROVENANCE)
          .bind(0, id)
          .bind(1, digest)
          .execute();
      handle.createUpdate(WithdrawalQueries.DELETE_ID).bind(0, id).bind(1, digest).execute();
      handle
          .createUpdate(WithdrawalQueries.DELETE_EMPTY_REPORT_ID)
          .bind(0, id)
          .bind(1, id)
          .execute();
    }
    for (String sql : WithdrawalQueries.ERASE_ARTIFACT) {
      handle.createUpdate(sql).bind(0, digest).execute();
    }
  }

  private record ReportRow(String issuer, String kid, String series) {}

  /**
   * Lifts the deletion of a digest: removes its tombstone. From then on the digest is one the
   * catalogue does not hold, until its bytes are stored again through the normal endpoints.
   *
   * @param digest the digest
   * @return the tombstone that was removed
   * @throws RefusedException if the digest is not deleted
   */
  public Tombstone lift(Sha256 digest) {
    Tombstone lifted =
        jdbi.inTransaction(handle -> {
          ArtifactStore.lock(handle, digest);
          Tombstone tombstone =
              ArtifactStore.tombstone(handle, digest)
                  .orElseThrow(
                      () -> new RefusedException("The digest " + digest + " is not deleted."));
          handle.createUpdate(WithdrawalQueries.DELETE_TOMBSTONE).bind(0, digest.hex()).execute();
          return tombstone;
        });
    LOG.atInfo()
        .setMessage("artifact.deletion_lifted")
        .addKeyValue("digest", digest.toString())
        .log();
    return lifted;
  }
}
