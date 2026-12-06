package org.openfitnessframework.off.catalogue.server;

import io.javalin.Javalin;
import io.javalin.compression.CompressionStrategy;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The HTTP server of the catalogue: the minimal health endpoints the CI test environment checks,
 * the OpenAPI document and the API routes; PROJ-3 adds the full health standard.
 */
public final class CatalogueServer {

  private static final Logger LOG = LoggerFactory.getLogger(CatalogueServer.class);

  private static final String JSON = "application/json";
  private static final String UP = "{\"status\":\"up\"}";
  private static final String DOWN = "{\"status\":\"down\"}";

  private CatalogueServer() {}

  /**
   * Creates the server without starting it.
   *
   * @param host interface to bind, e.g. {@code 0.0.0.0}
   * @param port port to bind, {@code 0} for a free one
   * @param readiness tells whether the critical dependencies can be used
   * @param openApi the OpenAPI document served at {@code /openapi.json}
   * @return the server, to be started by the caller
   */
  public static Javalin create(
      String host, int port, BooleanSupplier readiness, OpenApiDocument openApi) {
    return create(host, port, readiness, openApi, routes -> {});
  }

  /**
   * Creates the server with API routes, without starting it.
   *
   * @param host interface to bind, e.g. {@code 0.0.0.0}
   * @param port port to bind, {@code 0} for a free one
   * @param readiness tells whether the critical dependencies can be used
   * @param openApi the OpenAPI document served at {@code /openapi.json}
   * @param apiRoutes registers the API routes, e.g. {@link ArtifactRoutes#register}
   * @return the server, to be started by the caller
   */
  public static Javalin create(
      String host,
      int port,
      BooleanSupplier readiness,
      OpenApiDocument openApi,
      Consumer<RoutesConfig> apiRoutes) {
    Objects.requireNonNull(readiness, "readiness");
    byte[] openApiJson = openApi.json();
    return Javalin.create(config -> {
      config.startup.showJavalinBanner = false;
      config.startup.showOldJavalinVersionWarning = false;
      config.concurrency.useVirtualThreads = true;
      config.jetty.host = host;
      config.jetty.port = port;
      // Bytes are served exactly as stored: never compressed by the OFC
      config.http.compressionStrategy = CompressionStrategy.NONE;
      // Process only: never touches a dependency
      config.routes.get("/livez", ctx -> health(ctx, true));
      // No details in the body: callers learn nothing about the dependencies
      config.routes.get("/readyz", ctx -> health(ctx, readiness.getAsBoolean()));
      config.routes.get("/openapi.json", ctx -> ctx.contentType(JSON).result(openApiJson.clone()));
      config.routes.exception(
          ProblemException.class, (e, ctx) -> Problems.write(ctx, e.code(), e.detail()));
      config.routes.exception(
          Exception.class,
          (e, ctx) -> {
            // The class only: messages may carry SQL or internal details
            LOG.error("request.failed exception={}", e.getClass().getName());
            Problems.write(ctx, ProblemCode.INTERNAL_ERROR, "An unexpected error occurred.");
          });
      apiRoutes.accept(config.routes);
    });
  }

  private static void health(Context ctx, boolean up) {
    ctx.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .header("Cache-Control", "no-store")
        .contentType(JSON)
        .result(up ? UP : DOWN);
  }
}
