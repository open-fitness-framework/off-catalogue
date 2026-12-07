package org.openfitnessframework.off.catalogue.server;

import io.javalin.Javalin;
import io.javalin.compression.CompressionStrategy;
import io.javalin.config.RoutesConfig;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;
import org.openfitnessframework.off.catalogue.store.ArtifactDeletedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The HTTP server of the catalogue: the health endpoints ({@link HealthRoutes}), the OpenAPI
 * document and the API routes.
 */
public final class CatalogueServer {

  private static final Logger LOG = LoggerFactory.getLogger(CatalogueServer.class);

  private static final String JSON = "application/json";

  /**
   * The longest time a request may go without progress in either direction: a stalled upload is
   * aborted after it (PROJ-16 AC-15).
   */
  public static final Duration IDLE_TIMEOUT = Duration.ofSeconds(30);

  private CatalogueServer() {}

  /** Answers a problem: as an HTML page on page routes (PROJ-15), otherwise as problem JSON. */
  private static void problem(ProblemException e, io.javalin.http.Context ctx) {
    ErrorPage page = ctx.attribute(ErrorPage.ATTRIBUTE);
    if (page != null) {
      page.write(ctx, e);
    } else {
      Problems.write(ctx, e);
    }
  }

  /**
   * Creates the server without starting it.
   *
   * @param host interface to bind, e.g. {@code 0.0.0.0}
   * @param port port to bind, {@code 0} for a free one
   * @param health the health endpoints
   * @param openApi the OpenAPI document served at {@code /openapi.json}
   * @return the server, to be started by the caller
   */
  public static Javalin create(
      String host, int port, HealthRoutes health, OpenApiDocument openApi) {
    return create(host, port, health, openApi, routes -> {});
  }

  /**
   * Creates the server with API routes, without starting it.
   *
   * @param host interface to bind, e.g. {@code 0.0.0.0}
   * @param port port to bind, {@code 0} for a free one
   * @param health the health endpoints
   * @param openApi the OpenAPI document served at {@code /openapi.json}
   * @param apiRoutes registers the API routes, e.g. {@link ArtifactRoutes#register}
   * @return the server, to be started by the caller
   */
  public static Javalin create(
      String host,
      int port,
      HealthRoutes health,
      OpenApiDocument openApi,
      Consumer<RoutesConfig> apiRoutes) {
    return create(host, port, health, openApi, apiRoutes, IDLE_TIMEOUT);
  }

  /**
   * Creates the server with API routes and an idle time, without starting it.
   *
   * @param host interface to bind, e.g. {@code 0.0.0.0}
   * @param port port to bind, {@code 0} for a free one
   * @param health the health endpoints
   * @param openApi the OpenAPI document served at {@code /openapi.json}
   * @param apiRoutes registers the API routes, e.g. {@link ArtifactRoutes#register}
   * @param idleTimeout the longest time a request may go without reading or writing a byte
   * @return the server, to be started by the caller
   */
  public static Javalin create(
      String host,
      int port,
      HealthRoutes health,
      OpenApiDocument openApi,
      Consumer<RoutesConfig> apiRoutes,
      Duration idleTimeout) {
    Objects.requireNonNull(health, "health");
    long idleMillis = idleTimeout.toMillis();
    byte[] openApiJson = openApi.json();
    return Javalin.create(config -> {
      config.startup.showJavalinBanner = false;
      config.startup.showOldJavalinVersionWarning = false;
      config.concurrency.useVirtualThreads = true;
      config.jetty.host = host;
      config.jetty.port = port;
      // Every blocking read or write of a request fails after this long without progress
      config.jetty.modifyHttpConfiguration(http -> {
        http.setIdleTimeout(idleMillis);
        // Header values exactly as sent: Jetty's header cache otherwise hands out its own
        // spelling of well-known values (e.g. a Content-Type stored as the media type)
        http.setHeaderCacheCaseSensitive(true);
      });
      // Bytes are served exactly as stored: never compressed by the OFC
      config.http.compressionStrategy = CompressionStrategy.NONE;
      // PROJ-13: request id first, access log and request metrics at the end
      config.routes.before(RequestLog::begin);
      config.requestLogger.http(RequestLog::end);
      health.register(config.routes);
      config.routes.get("/openapi.json", ctx -> ctx.contentType(JSON).result(openApiJson.clone()));
      config.routes.exception(ProblemException.class, CatalogueServer::problem);
      // PROJ-12: a read of a legally deleted digest
      config.routes.exception(
          ArtifactDeletedException.class,
          (e, ctx) -> problem(Problems.deleted(e.tombstone(), 410), ctx));
      config.routes.exception(
          Exception.class,
          (e, ctx) -> {
            // Unexpected: the full trace (AC-4), accepting that messages may carry details
            LOG.atError().setMessage("request.failed").setCause(e).log();
            problem(
                new ProblemException(ProblemCode.INTERNAL_ERROR, "An unexpected error occurred."),
                ctx);
          });
      apiRoutes.accept(config.routes);
    });
  }
}
