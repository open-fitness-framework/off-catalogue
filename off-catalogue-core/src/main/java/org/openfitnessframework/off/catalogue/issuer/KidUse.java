package org.openfitnessframework.off.catalogue.issuer;

import java.time.Instant;

/**
 * One key an issuer signed stored reports with.
 *
 * @param kid the {@code kid} of the protected header
 * @param firstReportAt when the first report digest signed with it was stored
 * @param lastReportAt when the newest report digest signed with it was stored
 */
public record KidUse(String kid, Instant firstReportAt, Instant lastReportAt) {}
