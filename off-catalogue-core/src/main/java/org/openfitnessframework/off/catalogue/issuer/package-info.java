/**
 * The issuer directory (PROJ-9): the issuers that have stored reports, with the times of their
 * first and newest report, the number of distinct report ids and the keys they used. Filled only
 * from stored reports, in the ingest transaction; it never says or implies trust.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.issuer;

import org.jspecify.annotations.NullMarked;
