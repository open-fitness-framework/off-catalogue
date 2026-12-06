package org.openfitnessframework.off.catalogue.ownership;

/**
 * The SQL of the operator operations, in one place so that the {@code EXPLAIN} tests run exactly
 * these statements.
 */
final class OwnershipQueries {

  private OwnershipQueries() {}

  /** Type and owner of an id, by id, locked for the change. */
  static final String HELD_ID_FOR_UPDATE =
      "SELECT artifact_type, owner_sub FROM held_id WHERE id = ? FOR UPDATE";

  /** New owner of one id. */
  static final String REASSIGN_ID = "UPDATE held_id SET owner_sub = ? WHERE id = ?";

  /** Every id owned by a sub moves to another sub (ids owned by a sub). */
  static final String REASSIGN_OWNER = "UPDATE held_id SET owner_sub = ? WHERE owner_sub = ?";

  /** Digest provenance of a sub: pseudonym instead of the sub, labels removed. */
  static final String PSEUDONYMISE_PROVENANCE =
      "UPDATE artifact_provenance SET publisher_sub = ?, publisher_label = NULL"
          + " WHERE publisher_sub = ?";

  /** Id provenance of a sub: pseudonym instead of the sub, labels removed. */
  static final String PSEUDONYMISE_ID_PROVENANCE =
      "UPDATE artifact_id_provenance SET publisher_sub = ?, publisher_label = NULL"
          + " WHERE publisher_sub = ?";
}
