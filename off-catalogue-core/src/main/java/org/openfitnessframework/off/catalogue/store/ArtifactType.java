package org.openfitnessframework.off.catalogue.store;

import java.util.Optional;

/** The closed list of artifact types the catalogue holds, with their specification names. */
public enum ArtifactType {
  /** A fitness report (stored in PostgreSQL). */
  REPORT("report", true),
  /** A profile (stored in PostgreSQL). */
  PROFILE("profile", true),
  /** An assertion definition (stored in PostgreSQL). */
  DEFINITION("definition", true),
  /** A method (blob store). */
  METHOD("method", false),
  /** A schema (blob store). */
  SCHEMA("schema", false),
  /** A schema bundle (blob store). */
  SCHEMA_BUNDLE("schema-bundle", false),
  /** A codelist (blob store). */
  CODELIST("codelist", false),
  /** A configuration (blob store). */
  CONFIGURATION("configuration", false),
  /** Evidence (blob store), held by digest only, never under an id. */
  EVIDENCE("evidence", false);

  private final String specName;
  private final boolean inDatabase;

  ArtifactType(String specName, boolean inDatabase) {
    this.specName = specName;
    this.inDatabase = inDatabase;
  }

  /**
   * The name used in the API and the database.
   *
   * @return e.g. {@code schema-bundle}
   */
  public String specName() {
    return specName;
  }

  /**
   * Whether the bytes are kept in PostgreSQL (at most 1 MiB) rather than the blob store.
   *
   * @return true for report, profile and definition
   */
  public boolean inDatabase() {
    return inDatabase;
  }

  /**
   * Whether artifacts of this type are held under ids.
   *
   * @return false for evidence only
   */
  public boolean hasIds() {
    return this != EVIDENCE;
  }

  /**
   * Looks up a type by its exact specification name.
   *
   * @param name e.g. {@code report}
   * @return the type, or empty if the name is not one of the nine
   */
  public static Optional<ArtifactType> fromSpecName(String name) {
    for (ArtifactType type : values()) {
      if (type.specName.equals(name)) {
        return Optional.of(type);
      }
    }
    return Optional.empty();
  }
}
