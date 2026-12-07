package org.openfitnessframework.off.catalogue.store;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Withdraws a digest from search and reinstates it (PROJ-12). A withdrawal only hides the digest
 * from the search lists: bytes, metadata, resolution and the versions list keep working. It is not
 * a revocation and changes no evaluation.
 *
 * <p>Who may: for {@code report} and {@code evidence} the publisher who first stored the digest
 * (its provenance {@code sub}); for every other type a publisher who owns every id the digest is
 * held under. The withdrawal record and the mark on the search rows are written in one transaction,
 * under the digest's lock, so that a deletion never runs in between.
 */
public final class Withdrawals {

  private static final Logger LOG = LoggerFactory.getLogger(Withdrawals.class);

  private final Jdbi jdbi;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param dataSource the catalogue database (migrated)
   * @param clock the clock for the withdrawal time
   */
  public Withdrawals(DataSource dataSource, Clock clock) {
    this.jdbi = Jdbi.create(Objects.requireNonNull(dataSource, "dataSource"));
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * The state after a withdrawal or reinstatement.
   *
   * @param artifact the artifact
   * @param withdrawnAt the withdrawal time, or null if the digest is not withdrawn
   * @param changed whether the request changed anything
   */
  public record Result(Artifact artifact, @Nullable Instant withdrawnAt, boolean changed) {}

  /** Why a withdrawal or reinstatement was refused; nothing changed. */
  public static final class RefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The reasons. */
    public enum Reason {
      /** The catalogue does not hold the digest. */
      NOT_FOUND,
      /** The caller is neither the first publisher nor the owner of every id of the digest. */
      NOT_PERMITTED
    }

    private final Reason reason;

    RefusedException(Reason reason, String message) {
      super(message, null, false, false);
      this.reason = reason;
    }

    /**
     * Why.
     *
     * @return the reason
     */
    public Reason reason() {
      return reason;
    }
  }

  /**
   * Withdraws a digest. Repeating it changes nothing and keeps the first withdrawal time.
   *
   * @param sub the gateway {@code sub} of the checked publisher
   * @param digest the digest
   * @return the state afterwards
   * @throws RefusedException if the digest is not held or the caller may not withdraw it
   * @throws ArtifactDeletedException if the digest was legally deleted
   */
  public Result withdraw(String sub, Sha256 digest) {
    Objects.requireNonNull(sub, "sub");
    OffsetDateTime now =
        OffsetDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    Result result =
        jdbi.inTransaction(handle -> {
          Artifact artifact = checked(handle, sub, digest);
          int inserted =
              handle
                  .createUpdate(WithdrawalQueries.INSERT_WITHDRAWAL)
                  .bind(0, digest.hex())
                  .bind(1, now)
                  .execute();
          Instant at =
              ArtifactStore.withdrawnAt(handle, digest)
                  .orElseThrow(() -> new IllegalStateException("Withdrawal row missing."));
          markSearchRows(handle, artifact, OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
          return new Result(artifact, at, inserted > 0);
        });
    if (result.changed()) {
      LOG.atInfo()
          .setMessage("artifact.withdrawn")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", result.artifact().type().specName())
          .log();
    }
    return result;
  }

  /**
   * Reinstates a withdrawn digest. For a digest that is not withdrawn, nothing changes.
   *
   * @param sub the gateway {@code sub} of the checked publisher
   * @param digest the digest
   * @return the state afterwards
   * @throws RefusedException if the digest is not held or the caller may not reinstate it
   * @throws ArtifactDeletedException if the digest was legally deleted
   */
  public Result reinstate(String sub, Sha256 digest) {
    Objects.requireNonNull(sub, "sub");
    Result result =
        jdbi.inTransaction(handle -> {
          Artifact artifact = checked(handle, sub, digest);
          int deleted =
              handle
                  .createUpdate(WithdrawalQueries.DELETE_WITHDRAWAL)
                  .bind(0, digest.hex())
                  .execute();
          markSearchRows(handle, artifact, null);
          return new Result(artifact, null, deleted > 0);
        });
    if (result.changed()) {
      LOG.atInfo()
          .setMessage("artifact.reinstated")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", result.artifact().type().specName())
          .log();
    }
    return result;
  }

  /** Locks the digest, then checks that it is held, not deleted, and the caller may change it. */
  private static Artifact checked(Handle handle, String sub, Sha256 digest) {
    ArtifactStore.lock(handle, digest);
    Optional<Artifact> found = ArtifactStore.find(handle, digest);
    if (found.isEmpty()) {
      Optional<Tombstone> tombstone = ArtifactStore.tombstone(handle, digest);
      if (tombstone.isPresent()) {
        throw new ArtifactDeletedException(tombstone.get());
      }
      throw new RefusedException(
          RefusedException.Reason.NOT_FOUND, "The catalogue does not hold this digest.");
    }
    Artifact artifact = found.get();
    if (!mayChange(handle, sub, artifact)) {
      throw new RefusedException(
          RefusedException.Reason.NOT_PERMITTED,
          artifact.type() == ArtifactType.REPORT || artifact.type() == ArtifactType.EVIDENCE
              ? "Only the publisher who first stored this digest may withdraw or reinstate it."
              : "Only a publisher who owns every id of this digest may withdraw or reinstate it.");
    }
    return artifact;
  }

  private static boolean mayChange(Handle handle, String sub, Artifact artifact) {
    String digest = artifact.digest().hex();
    if (artifact.type() == ArtifactType.REPORT || artifact.type() == ArtifactType.EVIDENCE) {
      return handle
          .createQuery(WithdrawalQueries.FIRST_PUBLISHER)
          .bind(0, digest)
          .mapTo(String.class)
          .findOne()
          .map(sub::equals)
          .orElse(false);
    }
    return handle
        .createQuery(WithdrawalQueries.OWNS_EVERY_ID)
        .bind(0, sub)
        .bind(1, digest)
        .mapTo(Boolean.class)
        .one();
  }

  /**
   * Writes the withdrawal time (or null) onto the search rows of a report or profile and onto the
   * published version of a definition (its row in the definitions list).
   */
  private static void markSearchRows(
      Handle handle, Artifact artifact, @Nullable OffsetDateTime withdrawnAt) {
    String[] statements =
        switch (artifact.type()) {
          case REPORT -> WithdrawalQueries.MARK_REPORT;
          case PROFILE -> WithdrawalQueries.MARK_PROFILE;
          case DEFINITION -> WithdrawalQueries.MARK_DEFINITION;
          default -> new String[0];
        };
    for (String sql : statements) {
      handle
          .createUpdate(sql)
          .bindByType(0, withdrawnAt, OffsetDateTime.class)
          .bind(1, artifact.digest().hex())
          .execute();
    }
  }
}
