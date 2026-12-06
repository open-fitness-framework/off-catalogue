/**
 * Fetching of remote documents (gateway JWKS, later issuer JWKS) with the network controls of
 * Section 13: HTTPS (plain HTTP only where allowed), checked addresses, redirect, size and time
 * limits. The only package of the core besides {@code store.s3} that uses {@code java.net}.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.fetch;

import org.jspecify.annotations.NullMarked;
