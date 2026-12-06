package org.openfitnessframework.off.catalogue.issuer;

import java.time.Instant;
import java.util.List;

/**
 * One issuer of the directory.
 *
 * @param issuer the issuer URI, exactly as in its reports
 * @param firstReportAt when its first report digest was stored
 * @param lastReportAt when its newest report digest was stored
 * @param reportCount the number of distinct report ids stored for it
 * @param kids the most recently used keys, newest use first (at most {@link
 *     IssuerDirectory#MAX_KIDS})
 * @param kidsTruncated true if the issuer has used more keys than listed
 */
public record IssuerEntry(
    String issuer,
    Instant firstReportAt,
    Instant lastReportAt,
    long reportCount,
    List<KidUse> kids,
    boolean kidsTruncated) {

  /** Copies the list. */
  public IssuerEntry {
    kids = List.copyOf(kids);
  }

  /**
   * Where the issuer publishes its keys: the issuer URI itself, where PROJ-7 fetches them.
   *
   * @return the issuer URI
   */
  public String jwksUrl() {
    return issuer;
  }
}
