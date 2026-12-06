/**
 * The write-once, content-addressed artifact store: bytes of {@code report}, {@code profile} and
 * {@code definition} in PostgreSQL, the other artifact types in a {@link
 * org.openfitnessframework.off.catalogue.store.BlobStore} under {@code sha256/<hex>}. No HTTP.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.store;

import org.jspecify.annotations.NullMarked;
