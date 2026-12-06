/**
 * Health checks of the components the catalogue depends on ({@code db}, {@code storage}, {@code
 * gateway-jwks}), run with a time limit each and cached briefly. No HTTP: the server turns the
 * results into {@code /readyz} and {@code /health}.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.health;

import org.jspecify.annotations.NullMarked;
