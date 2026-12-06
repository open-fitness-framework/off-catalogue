package org.openfitnessframework.off.catalogue.server;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * The HTTP server of the catalogue. For now the minimal health endpoints the CI test environment
 * checks and the OpenAPI document; PROJ-3 adds the full health standard.
 */
public final class CatalogueServer {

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
    Objects.requireNonNull(readiness, "readiness");
    byte[] openApiJson = openApi.json();
    return Javalin.create(config -> {
      config.startup.showJavalinBanner = false;
      config.startup.showOldJavalinVersionWarning = false;
      config.concurrency.useVirtualThreads = true;
      config.jetty.host = host;
      config.jetty.port = port;
      // Process only: never touches a dependency
      config.routes.get("/livez", ctx -> health(ctx, true));
      // No details in the body: callers learn nothing about the dependencies
      config.routes.get("/readyz", ctx -> health(ctx, readiness.getAsBoolean()));
      config.routes.get("/openapi.json", ctx -> ctx.contentType(JSON).result(openApiJson.clone()));
    });
  }

  private static void health(Context ctx, boolean up) {
    ctx.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .header("Cache-Control", "no-store")
        .contentType(JSON)
        .result(up ? UP : DOWN);
  }
}
