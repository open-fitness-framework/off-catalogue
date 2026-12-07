package org.openfitnessframework.off.catalogue.server;

import io.javalin.http.Context;

/**
 * Writes a problem as an HTML page instead of {@code application/problem+json}: set as the request
 * attribute {@link #ATTRIBUTE} by the page routes (PROJ-15 AC-8), read by the exception handlers of
 * {@link CatalogueServer}.
 */
@FunctionalInterface
public interface ErrorPage {

  /** The request attribute that holds the error page of a page route. */
  String ATTRIBUTE = "ofc.errorPage";

  /**
   * Writes the problem.
   *
   * @param ctx the request
   * @param problem the problem, with status, code, detail and extra members
   */
  void write(Context ctx, ProblemException problem);
}
