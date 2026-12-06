package org.openfitnessframework.off.catalogue.publication;

import java.util.Objects;
import org.openfitnessframework.off.catalogue.store.DocumentSummary;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * A published profile or definition.
 *
 * @param digest the SHA-256 digest of the bytes
 * @param stored true if something was written, false if the same bytes were already held
 * @param summary the document's id, version and name (and kind or purpose)
 */
public record PublicationResult(Sha256 digest, boolean stored, DocumentSummary summary) {

  /** Checks the components. */
  public PublicationResult {
    Objects.requireNonNull(digest, "digest");
    Objects.requireNonNull(summary, "summary");
  }
}
