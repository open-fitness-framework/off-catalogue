package org.openfitnessframework.off.catalogue.ingest;

/**
 * The {@code report} object of a stored report (PROJ-7 AC-16).
 *
 * @param id the credential {@code id}
 * @param issuer the credential {@code issuer}
 * @param kid the {@code kid} of the protected header
 * @param equivocation whether another report of the same issuer and id has a payload that differs
 *     after JCS
 */
public record ReportInfo(String id, String issuer, String kid, boolean equivocation) {}
