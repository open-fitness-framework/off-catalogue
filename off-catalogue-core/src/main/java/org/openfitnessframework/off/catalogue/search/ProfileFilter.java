package org.openfitnessframework.off.catalogue.search;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The filters of a profile search (PROJ-8 AC-16), combined with AND; none lists all profiles.
 *
 * @param purpose the profile's {@code purpose.id}, or null
 * @param definition a definition id a requirement pins, or null
 * @param definitionDigest the sha-256 value of that definition (only with {@code definition}), or
 *     null
 */
public record ProfileFilter(
    @Nullable String purpose, @Nullable String definition, @Nullable String definitionDigest) {

  /** Checks the combination. */
  public ProfileFilter {
    if (definitionDigest != null && definition == null) {
      throw new IllegalArgumentException("definitionDigest needs definition.");
    }
    if (definitionDigest != null && !Sha256.isValid(definitionDigest)) {
      throw new IllegalArgumentException("definitionDigest must be 64 lowercase hex characters.");
    }
  }

  /** A fingerprint of every filter, for the cursor. */
  String fingerprint() {
    return ReportFilter.fingerprint(
        List.of(
            "profiles",
            purpose == null ? "" : "purpose",
            purpose == null ? "" : purpose,
            definition == null ? "" : "definition",
            definition == null ? "" : definition,
            definitionDigest == null ? "" : "definitionDigest",
            definitionDigest == null ? "" : definitionDigest));
  }
}
