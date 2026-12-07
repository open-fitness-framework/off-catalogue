package org.openfitnessframework.off.catalogue.ownership;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The operator operations on ownership and provenance: reassigning ids and pseudonymising a
 * publisher. Each runs in one transaction: everything changes or nothing.
 */
public final class OwnershipAdmin {

  private static final Logger LOG = LoggerFactory.getLogger(OwnershipAdmin.class);

  private final Jdbi jdbi;
  private final Supplier<UUID> uuids;

  /**
   * Creates the operations.
   *
   * @param dataSource the catalogue database (migrated)
   * @param uuids source of the random part of pseudonyms
   */
  public OwnershipAdmin(DataSource dataSource, Supplier<UUID> uuids) {
    this.jdbi = Jdbis.create(dataSource);
    this.uuids = Objects.requireNonNull(uuids, "uuids");
  }

  /**
   * Makes {@code to} the owner of one id.
   *
   * @param id the id, compared exactly
   * @param to the new owner's {@code sub}
   * @return 1 if the owner changed, 0 if {@code to} owned it already
   * @throws OwnershipException if {@code to} is invalid, the id is not held or is a report id
   */
  public int reassignId(String id, String to) {
    checkTarget(to);
    int changed =
        jdbi.inTransaction(handle -> {
          HeldId held =
              handle
                  .createQuery(OwnershipQueries.HELD_ID_FOR_UPDATE)
                  .bind(0, id)
                  .map((rs, ctx) ->
                      new HeldId(rs.getString("artifact_type"), rs.getString("owner_sub")))
                  .findOne()
                  .orElseThrow(
                      () -> new OwnershipException("The catalogue does not hold this id."));
          if ("report".equals(held.artifactType())) {
            throw new OwnershipException("Report ids have no owner.");
          }
          if (to.equals(held.ownerSub())) {
            return 0;
          }
          return handle
              .createUpdate(OwnershipQueries.REASSIGN_ID)
              .bind(0, to)
              .bind(1, id)
              .execute();
        });
    LOG.atInfo()
        .setMessage("ownership.reassigned")
        .addKeyValue("id", id)
        .addKeyValue("ids", changed)
        .addKeyValue("newPublisher", to)
        .log();
    return changed;
  }

  /**
   * Moves every id owned by {@code from} to {@code to}.
   *
   * @param from the previous owner's {@code sub}
   * @param to the new owner's {@code sub}
   * @return the number of ids changed
   * @throws OwnershipException if {@code from} is empty or {@code to} is invalid
   */
  public int reassignOwner(String from, String to) {
    if (from.isEmpty()) {
      throw new OwnershipException("--from must not be empty.");
    }
    checkTarget(to);
    int changed =
        from.equals(to)
            ? 0
            : jdbi.inTransaction(handle ->
                handle
                    .createUpdate(OwnershipQueries.REASSIGN_OWNER)
                    .bind(0, to)
                    .bind(1, from)
                    .execute());
    LOG.atInfo()
        .setMessage("ownership.reassigned")
        .addKeyValue("ids", changed)
        .addKeyValue("previousPublisher", from)
        .addKeyValue("newPublisher", to)
        .log();
    return changed;
  }

  private static void checkTarget(String to) {
    if (to.isEmpty()) {
      throw new OwnershipException("--to must not be empty.");
    }
    if (to.startsWith(Publisher.ERASED_PREFIX)) {
      throw new OwnershipException(
          "--to must not start with " + Publisher.ERASED_PREFIX + ": no token can carry it.");
    }
    if (!Publisher.isValidSub(to)) {
      throw new OwnershipException(
          "--to must be at most " + Publisher.MAX_SUB_LENGTH + " characters of valid text.");
    }
  }

  /** What a pseudonymisation changed. */
  public record Pseudonymised(@Nullable String pseudonym, int ids, int provenance) {

    /**
     * The number of records changed.
     *
     * @return owned ids plus provenance records
     */
    public int records() {
      return ids + provenance;
    }
  }

  /**
   * Replaces every recorded occurrence of {@code sub} (owner of ids, provenance) by one new
   * pseudonym {@code erased:<uuid>} and removes every label recorded by it.
   *
   * @param sub the {@code sub} to erase
   * @return the pseudonym (null when nothing was recorded for the sub) and the counts
   * @throws OwnershipException if {@code sub} is empty
   */
  public Pseudonymised pseudonymise(String sub) {
    if (sub.isEmpty()) {
      throw new OwnershipException("--sub must not be empty.");
    }
    String pseudonym = Publisher.ERASED_PREFIX + uuids.get();
    Pseudonymised result =
        jdbi.inTransaction(handle -> {
          int ids = update(handle, OwnershipQueries.REASSIGN_OWNER, pseudonym, sub);
          int provenance =
              update(handle, OwnershipQueries.PSEUDONYMISE_PROVENANCE, pseudonym, sub)
                  + update(handle, OwnershipQueries.PSEUDONYMISE_ID_PROVENANCE, pseudonym, sub);
          return new Pseudonymised(ids + provenance == 0 ? null : pseudonym, ids, provenance);
        });
    // Never the erased sub
    LOG.atInfo()
        .setMessage("publisher.pseudonymised")
        .addKeyValue("pseudonym", result.pseudonym())
        .addKeyValue("ids", result.ids())
        .addKeyValue("provenance", result.provenance())
        .log();
    return result;
  }

  private static int update(Handle handle, String sql, String pseudonym, String sub) {
    return handle.createUpdate(sql).bind(0, pseudonym).bind(1, sub).execute();
  }

  private record HeldId(String artifactType, @Nullable String ownerSub) {}
}
