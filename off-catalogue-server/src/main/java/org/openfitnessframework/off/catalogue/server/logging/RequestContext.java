package org.openfitnessframework.off.catalogue.server.logging;

import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * The log context of the request being handled on this thread (PROJ-13 AC-3, AC-7): its {@code
 * requestId} and, once a gateway token is accepted, the {@code publisher} (gateway {@code sub}).
 * The encoder adds both to every line written while they are set.
 */
public final class RequestContext {

  /** Member and context key of the request id. */
  public static final String REQUEST_ID = "requestId";

  /** Member and context key of the gateway {@code sub}. */
  public static final String PUBLISHER = "publisher";

  /** Header that carries the request id in both directions. */
  public static final String HEADER = "X-Request-Id";

  private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

  private RequestContext() {}

  /**
   * The request id: the given header value if it has 1 to 128 characters from {@code
   * [A-Za-z0-9._-]}, otherwise a new one (EC-1).
   *
   * @param header the {@code X-Request-Id} sent, or null
   * @return the id of the request
   */
  public static String requestId(@Nullable String header) {
    if (header != null && VALID.matcher(header).matches()) {
      return header;
    }
    return UUID.randomUUID().toString();
  }

  /**
   * Starts the context of a request on this thread; any context left by an earlier request is
   * dropped.
   *
   * @param requestId the request id
   */
  public static void begin(String requestId) {
    MDC.clear();
    MDC.put(REQUEST_ID, requestId);
  }

  /**
   * Marks the request as made by a publisher: its lines carry {@code publisher} from now on.
   *
   * @param sub the gateway {@code sub}
   */
  public static void publisher(String sub) {
    MDC.put(PUBLISHER, sub);
  }

  /** Ends the context of the request on this thread. */
  public static void end() {
    MDC.clear();
  }
}
