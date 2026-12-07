package org.openfitnessframework.off.catalogue.e2e.perf;

import java.util.SplittableRandom;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * A request shape: how its requests are drawn from the data set, what it answers, and its budget.
 *
 * @param name the name in the summary
 * @param criterion the acceptance criterion it belongs to (AC-9 … AC-14)
 * @param budgetMs the p95 budget of the PRD, or null for a shape without budget (AC-14)
 * @param expectedStatus the status every request must answer
 * @param search whether the answer is a page of items (EC-5: at least 90 % non-empty)
 * @param draw the next request, drawn with the shape's random numbers
 */
record Shape(
    String name,
    String criterion,
    @Nullable Integer budgetMs,
    int expectedStatus,
    boolean search,
    Function<SplittableRandom, Request> draw) {

  /** One HTTP request. */
  @SuppressWarnings("ArrayRecordComponent") // never compared
  record Request(
      String method,
      String pathAndQuery,
      byte @Nullable [] body,
      @Nullable String contentType,
      @Nullable String authorization) {

    static Request get(String pathAndQuery) {
      return new Request("GET", pathAndQuery, null, null, null);
    }

    static Request post(String path, byte[] body, String contentType, @Nullable String token) {
      return new Request("POST", path, body, contentType, token == null ? null : "Bearer " + token);
    }
  }
}
