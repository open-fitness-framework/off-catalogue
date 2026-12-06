package org.openfitnessframework.off.catalogue.publication;

import java.util.Objects;

/**
 * One reason a document was refused: an off-core violation passed through unchanged, or one of the
 * catalogue's own reasons.
 *
 * @param code off-core's violation code (e.g. {@code SCHEMA_VIOLATION}) or the catalogue's code
 *     (e.g. {@code UNRESOLVED_DEFINITION})
 * @param pointer JSON Pointer into the document, {@code ""} for the whole document
 * @param message English text for humans; never contains the document bytes beyond what off-core
 *     quotes
 */
public record PublicationViolation(String code, String pointer, String message) {

  /** Checks the components. */
  public PublicationViolation {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(pointer, "pointer");
    Objects.requireNonNull(message, "message");
  }
}
