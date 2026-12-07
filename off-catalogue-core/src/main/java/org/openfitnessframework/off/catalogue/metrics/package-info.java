/**
 * The catalogue's metrics (PROJ-13): one process-wide Prometheus registry and the metrics the core
 * counts. Label values come only from fixed sets in the code. No HTTP: the server exposes the
 * registry.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.metrics;

import org.jspecify.annotations.NullMarked;
