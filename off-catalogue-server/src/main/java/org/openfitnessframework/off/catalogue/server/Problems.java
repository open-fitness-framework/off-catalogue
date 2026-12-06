package org.openfitnessframework.off.catalogue.server;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Writes RFC 9457 problem responses with a stable {@code code}. */
public final class Problems {

  /** Media type of problem responses. */
  public static final String MEDIA_TYPE = "application/problem+json";

  /** Seconds a client should wait before retrying a {@code 503}. */
  public static final int RETRY_AFTER_SECONDS = 10;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Problems() {}

  /**
   * Writes a problem response.
   *
   * @param ctx the request
   * @param code the problem code
   * @param detail English explanation, safe to show
   */
  public static void write(Context ctx, ProblemCode code, String detail) {
    HttpStatus status = HttpStatus.forStatus(code.status());
    ObjectNode body = JSON.createObjectNode();
    body.put("type", "about:blank");
    body.put("title", status.getMessage());
    body.put("status", code.status());
    body.put("code", code.name());
    body.put("detail", detail);
    ctx.status(code.status());
    ctx.header("Cache-Control", "no-store");
    if (code.retryable()) {
      ctx.header("Retry-After", String.valueOf(RETRY_AFTER_SECONDS));
    }
    if (code.status() == 401) {
      ctx.header("WWW-Authenticate", "Bearer");
    }
    ctx.contentType(MEDIA_TYPE);
    if ("HEAD".equals(ctx.method().name())) {
      // HEAD: same status and headers, no body
      ctx.result("");
      return;
    }
    ctx.result(JSON.writeValueAsBytes(body));
  }
}
