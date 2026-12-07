package org.openfitnessframework.off.catalogue.store;

import java.util.Optional;

/** The reason category of a legal deletion (PROJ-12), the only reason the catalogue keeps. */
public enum DeletionReason {
  /** The artifact contains personal data that must be erased. */
  PERSONAL_DATA("personal-data"),
  /** The artifact infringes copyright. */
  COPYRIGHT("copyright"),
  /** The artifact's content is illegal. */
  ILLEGAL_CONTENT("illegal-content"),
  /** A court ordered the deletion. */
  COURT_ORDER("court-order"),
  /** Any other legal reason. */
  OTHER("other");

  private final String category;

  DeletionReason(String category) {
    this.category = category;
  }

  /**
   * The category as used by the command, the API and the database.
   *
   * @return e.g. {@code court-order}
   */
  public String category() {
    return category;
  }

  /**
   * Looks up a category by its exact name.
   *
   * @param category e.g. {@code personal-data}
   * @return the reason, or empty if the name is not one of the five
   */
  public static Optional<DeletionReason> fromCategory(String category) {
    for (DeletionReason reason : values()) {
      if (reason.category.equals(category)) {
        return Optional.of(reason);
      }
    }
    return Optional.empty();
  }
}
