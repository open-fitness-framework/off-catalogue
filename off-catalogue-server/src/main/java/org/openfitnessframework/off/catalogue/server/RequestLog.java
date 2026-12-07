package org.openfitnessframework.off.catalogue.server;

import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import io.javalin.router.Endpoint;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.logging.RequestContext;
import org.openfitnessframework.off.catalogue.server.metrics.ServerMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The request id and the access log of the API port (PROJ-13 AC-7, AC-8, AC-12): takes over or
 * generates the request id at the start of a request; at its end logs {@code http.request} and
 * counts it in the request metrics.
 */
final class RequestLog {

  private static final Logger LOG = LoggerFactory.getLogger(RequestLog.class);

  /** Route label of a request that matched no route. */
  static final String UNMATCHED = "unmatched";

  /** Method label of a method outside the fixed set. */
  static final String OTHER_METHOD = "OTHER";

  /** The public read that uses {@code POST} (PROJ-8): logged at {@code DEBUG} like every read. */
  static final String SEARCH_ROUTE = "/v1/reports/search";

  private static final String REQUEST_ID_ATTRIBUTE = "ofc.requestId";

  private static final String START_ATTRIBUTE = "ofc.start";

  private static final Set<String> METHODS =
      Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE");

  private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

  private RequestLog() {}

  /**
   * First step of every request: the request id, in the response and the log context.
   *
   * @param ctx the request
   */
  static void begin(Context ctx) {
    String id = RequestContext.requestId(ctx.header(RequestContext.HEADER));
    ctx.attribute(REQUEST_ID_ATTRIBUTE, id);
    ctx.attribute(START_ATTRIBUTE, System.nanoTime());
    ctx.header(RequestContext.HEADER, id);
    RequestContext.begin(id);
  }

  /**
   * Last step of every request: {@code http.request} and the request metrics; ends the log context.
   * Never throws: logging cannot fail a request.
   *
   * @param ctx the request
   * @param durationMs the time Javalin measured
   */
  static void end(Context ctx, @Nullable Float durationMs) {
    try {
      String id = ctx.attribute(REQUEST_ID_ATTRIBUTE);
      if (id != null) {
        // The same thread in practice; set again in case Javalin ends the request elsewhere
        RequestContext.begin(id);
        String sub = ctx.attribute(RequestContext.PUBLISHER);
        if (sub != null) {
          RequestContext.publisher(sub);
        }
      }
      String route = route(ctx);
      String method = method(ctx.method());
      int status = ctx.res().getStatus();
      ProblemCode code = ctx.attribute(Problems.CODE_ATTRIBUTE);
      double millis = durationMs == null ? 0 : durationMs.doubleValue();
      ServerMetrics.HTTP_REQUESTS
          .labelValues(route, method, Integer.toString(status), ServerMetrics.code(code))
          .inc();
      ServerMetrics.HTTP_REQUEST_DURATION.labelValues(route, method).observe(millis / 1000);
      var line =
          (isWrite(method, route) ? LOG.atInfo() : LOG.atDebug())
              .setMessage("http.request")
              .addKeyValue("method", method)
              .addKeyValue("route", route)
              .addKeyValue("status", status);
      if (code != null) {
        line = line.addKeyValue("code", code.name());
      }
      line.addKeyValue("durationMs", Math.round(millis * 10) / 10.0).log();
    } catch (RuntimeException e) {
      // Never fail or disturb a request because of its log line
    } finally {
      RequestContext.end();
    }
  }

  /**
   * Whether the request is a write: an upload, publication or ingest. The public search is a read
   * although it uses {@code POST}.
   *
   * @param method the method label
   * @param route the route label
   * @return true for a write
   */
  static boolean isWrite(String method, String route) {
    return !READS.contains(method) && !SEARCH_ROUTE.equals(route);
  }

  /** The route template, never the concrete path or query string. */
  static String route(Context ctx) {
    Endpoint endpoint;
    try {
      endpoint = ctx.endpoints().matchedHttpEndpoint();
    } catch (RuntimeException e) {
      return UNMATCHED;
    }
    if (endpoint == null || endpoint.method.equals(HandlerType.BEFORE)) {
      return UNMATCHED;
    }
    return endpoint.path;
  }

  /** The method, from a fixed set. */
  static String method(HandlerType type) {
    String name = type.name();
    return METHODS.contains(name) ? name : OTHER_METHOD;
  }
}
