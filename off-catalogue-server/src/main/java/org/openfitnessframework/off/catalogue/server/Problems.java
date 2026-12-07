package org.openfitnessframework.off.catalogue.server;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.catalogue.store.Tombstone;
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
    write(ctx, code, detail, violations, code.status(), Map.of());
  }

  /**
   * Writes the problem of an exception: its status, violations and extra members.
   *
   * @param ctx the request
   * @param e the problem
   */
  public static void write(Context ctx, ProblemException e) {
    write(ctx, e.code(), e.detail(), e.violations(), e.status(), e.members());
  }

  /**
   * The answer for a legally deleted digest (PROJ-12): {@code ARTIFACT_DELETED} with {@code
   * deletedAt} and {@code reason} (the category), never more.
   *
   * @param tombstone the tombstone
   * @param status {@code 410} when reading, {@code 409} when storing
   * @return the problem
   */
  public static ProblemException deleted(Tombstone tombstone, int status) {
    Map<String, String> members = new LinkedHashMap<>();
    members.put("deletedAt", DateTimeFormatter.ISO_INSTANT.format(tombstone.deletedAt()));
    members.put("reason", tombstone.reason().category());
    return new ProblemException(
        ProblemCode.ARTIFACT_DELETED,
        status == 410
            ? "The artifact was deleted for a legal reason."
            : "These bytes were deleted for a legal reason and are not stored again.",
        status,
        members);
  }

  private static void write(
      Context ctx,
      ProblemCode code,
      String detail,
      List<ProblemException.Violation> violations,
      int statusCode,
      Map<String, String> members) {
    HttpStatus status = HttpStatus.forStatus(statusCode);
    ObjectNode body = JSON.createObjectNode();
    body.put("type", "about:blank");
    body.put("title", status.getMessage());
    body.put("status", statusCode);
    body.put("code", code.name());
    body.put("detail", detail);
    members.forEach(body::put);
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
    ctx.status(statusCode);
    ctx.header("Cache-Control", "no-store");
    if (code.retryable()) {
      ctx.header("Retry-After", String.valueOf(RETRY_AFTER_SECONDS));
    }
    if (statusCode == 401) {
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
