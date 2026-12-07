package org.openfitnessframework.off.catalogue.server;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Writes RFC 9457 problem responses with a stable {@code code}. */
public final class Problems {

  /** Media type of problem responses. */
  public static final String MEDIA_TYPE = "application/problem+json";

  /** Seconds a client should wait before retrying a {@code 503}. */
  public static final int RETRY_AFTER_SECONDS = 10;

  /** Request attribute with the {@link ProblemCode} of the answer, for the access log. */
  public static final String CODE_ATTRIBUTE = "ofc.problemCode";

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
    write(ctx, code, detail, List.of());
  }

  /**
   * Writes a problem response with the violations of the input.
   *
   * @param ctx the request
   * @param code the problem code
   * @param detail English explanation, safe to show
   * @param violations written as {@code violations} ({@code code}, {@code pointer}, {@code
   *     message}) when not empty
   */
  public static void write(
      Context ctx, ProblemCode code, String detail, List<ProblemException.Violation> violations) {
    HttpStatus status = HttpStatus.forStatus(code.status());
    ObjectNode body = JSON.createObjectNode();
    body.put("type", "about:blank");
    body.put("title", status.getMessage());
    body.put("status", code.status());
    body.put("code", code.name());
    body.put("detail", detail);
    if (!violations.isEmpty()) {
      ArrayNode array = body.putArray("violations");
      for (ProblemException.Violation violation : violations) {
        ObjectNode item = array.addObject();
        item.put("code", violation.code());
        item.put("pointer", violation.pointer());
        item.put("message", violation.message());
      }
    }
    ctx.attribute(CODE_ATTRIBUTE, code);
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
