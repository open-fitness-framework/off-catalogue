package org.openfitnessframework.off.catalogue.e2e.perf;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The latency measurements (AC-8 to AC-14) and the concurrent phase (AC-15), from the runner over
 * the published port. Only sending a request and reading its whole answer is timed; drawing values
 * and signing an ingested report happen before.
 */
final class Measurement {

  static final int WARMUPS = 50;
  static final int SAMPLES = 500;

  /** EC-5: the least share of non-empty answers of a search shape. */
  static final double MIN_NON_EMPTY = 0.9;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String baseUrl;
  private final HttpClient client;

  Measurement(String baseUrl) {
    this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
    this.client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  /** A response: status, body and the time it took in nanoseconds. */
  @SuppressWarnings("ArrayRecordComponent") // never compared
  record Response(int status, byte[] body, long nanos) {}

  Response send(Shape.Request request) throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(baseUrl + request.pathAndQuery()))
            .timeout(Duration.ofSeconds(60));
    byte[] body = request.body();
    if (body != null) {
      builder.method(request.method(), HttpRequest.BodyPublishers.ofByteArray(body));
    } else {
      builder.method(request.method(), HttpRequest.BodyPublishers.noBody());
    }
    String type = request.contentType();
    if (type != null) {
      builder.header("Content-Type", type);
    }
    String authorization = request.authorization();
    if (authorization != null) {
      builder.header("Authorization", authorization);
    }
    HttpRequest built = builder.build();
    long started = System.nanoTime();
    HttpResponse<byte[]> response = client.send(built, HttpResponse.BodyHandlers.ofByteArray());
    long nanos = System.nanoTime() - started;
    return new Response(response.statusCode(), response.body(), nanos);
  }

  /** Whether a page answer has at least one item. */
  static boolean nonEmpty(byte[] body) {
    try {
      JsonNode items = JSON.readTree(body).path("items");
      return items.isArray() && !items.isEmpty();
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** The value at a percentile (nearest rank) of sorted values. */
  static double percentile(double[] sorted, double p) {
    if (sorted.length == 0) {
      return Double.NaN;
    }
    int rank = (int) Math.ceil(p / 100.0 * sorted.length);
    return sorted[Math.max(0, Math.min(sorted.length - 1, rank - 1))];
  }

  /** The state of a shape in the summary (AC-13, AC-19). */
  enum State {
    PASSED("passed"),
    OVER_BUDGET("over budget"),
    FAILED("failed"),
    MEASURED("measured, no budget"),
    LOCAL("local, budget not checked");

    final String label;

    State(String label) {
      this.label = label;
    }
  }

  /** The state of a p95 against a budget (AC-13). */
  static State judge(double p95, @Nullable Integer budgetMs, boolean checksBudgets) {
    if (budgetMs == null) {
      return State.MEASURED;
    }
    if (!checksBudgets) {
      return State.LOCAL;
    }
    if (p95 <= budgetMs) {
      return State.PASSED;
    }
    return p95 <= 2.0 * budgetMs ? State.OVER_BUDGET : State.FAILED;
  }

  /** The result of one shape. */
  record ShapeResult(
      Shape shape,
      int samples,
      double p50,
      double p95,
      double p99,
      double nonEmptyShare,
      State state,
      @Nullable String problem) {}

  /** Measures a shape sequentially: warm-up, then the timed requests (AC-8). */
  ShapeResult measure(Shape shape, boolean checksBudgets) throws InterruptedException {
    SplittableRandom random = new SplittableRandom(PerfConfig.SEED ^ shape.name().hashCode());
    String problem = null;
    for (int i = 0; i < WARMUPS && problem == null; i++) {
      problem = check(shape, send(shape, random));
    }
    double[] millis = new double[SAMPLES];
    int nonEmpty = 0;
    for (int i = 0; i < SAMPLES && problem == null; i++) {
      Response response = send(shape, random);
      problem = check(shape, response);
      millis[i] = response.nanos() / 1e6;
      if (shape.search() && nonEmpty(response.body())) {
        nonEmpty++;
      }
    }
    double[] sorted = millis.clone();
    Arrays.sort(sorted);
    double share = shape.search() ? nonEmpty / (double) SAMPLES : 1.0;
    if (problem == null && share < MIN_NON_EMPTY) {
      problem =
          String.format(
              java.util.Locale.ROOT,
              "only %.0f %% of the answers have an item (at least 90 %% needed, EC-5)",
              share * 100);
    }
    double p95 = percentile(sorted, 95);
    State state = problem != null ? State.FAILED : judge(p95, shape.budgetMs(), checksBudgets);
    return new ShapeResult(
        shape, SAMPLES, percentile(sorted, 50), p95, percentile(sorted, 99), share, state, problem);
  }

  private Response send(Shape shape, SplittableRandom random) throws InterruptedException {
    Shape.Request request = shape.draw().apply(random);
    try {
      return send(request);
    } catch (IOException e) {
      return new Response(
          -1, String.valueOf(e.getMessage()).getBytes(java.nio.charset.StandardCharsets.UTF_8), 0);
    }
  }

  private static @Nullable String check(Shape shape, Response response) {
    if (response.status() == shape.expectedStatus()) {
      return null;
    }
    String body = new String(response.body(), java.nio.charset.StandardCharsets.UTF_8);
    return "answered "
        + (response.status() < 0 ? "no response" : String.valueOf(response.status()))
        + " instead of "
        + shape.expectedStatus()
        + ": "
        + (body.length() > 300 ? body.substring(0, 300) + "…" : body);
  }

  private record ClientResult(
      List<Double> millis, Map<String, Long> statuses, long failed, List<String> examples) {}

  /** The result of the concurrent phase (AC-15). */
  record ConcurrentResult(
      int clients,
      Duration duration,
      long requests,
      double requestsPerSecond,
      double p95,
      Map<String, Long> statuses,
      long serverErrors,
      long failedRequests,
      List<String> examples) {}

  /** {@code clients} clients send a mix of the shapes for {@code duration} (AC-15). */
  ConcurrentResult concurrent(List<Shape> shapes, int clients, Duration duration)
      throws InterruptedException {
    Instant end = Instant.now().plus(duration);
    ExecutorService pool = Executors.newFixedThreadPool(clients);
    List<Future<ClientResult>> results = new ArrayList<>();
    long started = System.nanoTime();
    for (int c = 0; c < clients; c++) {
      SplittableRandom random = new SplittableRandom(PerfConfig.SEED * 31 + c);
      results.add(
          pool.submit(() -> {
            List<Double> millis = new ArrayList<>();
            Map<String, Long> statuses = new TreeMap<>();
            List<String> examples = new ArrayList<>();
            long failed = 0;
            while (Instant.now().isBefore(end)) {
              Shape shape = shapes.get(random.nextInt(shapes.size()));
              Shape.Request request = shape.draw().apply(random);
              try {
                Response response = send(request);
                millis.add(response.nanos() / 1e6);
                statuses.merge(String.valueOf(response.status()), 1L, Long::sum);
                if (response.status() >= 500 && examples.size() < 3) {
                  examples.add(shape.name() + " → " + response.status());
                }
              } catch (IOException e) {
                failed++;
                statuses.merge("no response", 1L, Long::sum);
                if (examples.size() < 3) {
                  examples.add(shape.name() + " → " + e);
                }
              }
            }
            return new ClientResult(millis, statuses, failed, examples);
          }));
    }
    pool.shutdown();
    List<Double> all = new ArrayList<>();
    Map<String, Long> statuses = new TreeMap<>();
    long failed = 0;
    List<String> examples = new ArrayList<>();
    for (Future<ClientResult> f : results) {
      ClientResult out;
      try {
        out = f.get();
      } catch (java.util.concurrent.ExecutionException e) {
        throw new IllegalStateException("a client of the concurrent phase failed", e.getCause());
      }
      all.addAll(out.millis());
      out.statuses().forEach((k, v) -> statuses.merge(k, v, Long::sum));
      failed += out.failed();
      for (String x : out.examples()) {
        if (examples.size() < 5) {
          examples.add(x);
        }
      }
    }
    double seconds = (System.nanoTime() - started) / 1e9;
    double[] sorted = all.stream().mapToDouble(Double::doubleValue).sorted().toArray();
    long serverErrors =
        statuses.entrySet().stream()
            .filter(e -> e.getKey().startsWith("5"))
            .mapToLong(Map.Entry::getValue)
            .sum();
    long requests = sorted.length + failed;
    return new ConcurrentResult(
        clients,
        duration,
        requests,
        requests / seconds,
        percentile(sorted, 95),
        statuses,
        serverErrors,
        failed,
        examples);
  }
}
