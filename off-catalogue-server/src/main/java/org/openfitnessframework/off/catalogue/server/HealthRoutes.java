package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.openfitnessframework.off.catalogue.health.ComponentResult;
import org.openfitnessframework.off.catalogue.health.HealthChecks;
import org.openfitnessframework.off.catalogue.health.HealthReport;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The health endpoints: {@code /livez} (the process only), {@code /readyz} (the critical
 * components, without details) and {@code /health} (every configured component, only with the
 * health token).
 */
public final class HealthRoutes {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String JSON_TYPE = "application/json";
  private static final String UP = "{\"status\":\"up\"}";
  private static final String DOWN = "{\"status\":\"down\"}";

  private final HealthChecks checks;
  private final HealthToken token;
  private final BuildInfo build;

  /**
   * Creates the routes.
   *
   * @param checks the configured components
   * @param token the health token
   * @param build version and commit of the image
   */
  public HealthRoutes(HealthChecks checks, HealthToken token, BuildInfo build) {
    this.checks = Objects.requireNonNull(checks, "checks");
    this.token = Objects.requireNonNull(token, "token");
    this.build = Objects.requireNonNull(build, "build");
  }

  /**
   * Registers the endpoints.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    // Process only: never touches a dependency
    routes.get("/livez", ctx -> probe(ctx, true));
    // No details in the body: callers learn nothing about the dependencies
    routes.get(
        "/readyz", ctx -> probe(ctx, checks.checkCritical().status() != HealthReport.Status.DOWN));
    routes.get("/health", this::health);
  }

  private static void probe(Context ctx, boolean up) {
    ctx.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .header("Cache-Control", "no-store")
        .contentType(JSON_TYPE)
        .result(up ? UP : DOWN);
  }

  private void health(Context ctx) {
    ctx.header("Cache-Control", "no-store");
    if (!token.accepts(ctx.header("Authorization"))) {
      ctx.status(HttpStatus.UNAUTHORIZED).header("WWW-Authenticate", "Bearer").result("");
      return;
    }
    HealthReport report = checks.checkAll();
    HealthReport.Status status = report.status();
    ObjectNode body = JSON.createObjectNode();
    body.put("status", status.name().toLowerCase(java.util.Locale.ROOT));
    body.put("version", build.version());
    body.put("commit", build.commit());
    ObjectNode components = body.putObject("checks");
    for (ComponentResult result : report.components()) {
      ObjectNode entry = components.putObject(result.name());
      entry.put("status", result.up() ? "up" : "down");
      entry.put("critical", result.critical());
      Long latency = result.latencyMs();
      if (latency != null) {
        entry.put("latencyMs", latency.longValue());
      }
      String error = result.error();
      if (error != null) {
        entry.put("error", error);
      }
    }
    ctx.status(status == HealthReport.Status.DOWN ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
        .contentType(JSON_TYPE)
        .result(JSON.writeValueAsBytes(body));
  }
}
