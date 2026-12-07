package org.openfitnessframework.off.catalogue.server.metrics;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The management port (PROJ-13 AC-11): {@code GET /metrics} in the Prometheus text format, nothing
 * else ({@code 404}). Runs on the JDK's HTTP server with one thread; created only when metrics are
 * on. Never routed through the gateway; no authentication of its own.
 */
public final class MetricsServer implements AutoCloseable {

  /** The path of the metrics. */
  public static final String PATH = "/metrics";

  private final HttpServer server;
  private final ExecutorService executor;

  private MetricsServer(HttpServer server, ExecutorService executor) {
    this.server = server;
    this.executor = executor;
  }

  /**
   * Binds the port and starts serving.
   *
   * @param host interface to bind
   * @param port port to bind, {@code 0} for a free one
   * @param registry the metrics to serve
   * @return the running server
   * @throws IOException if the port cannot be bound (e.g. it is in use)
   */
  public static MetricsServer start(String host, int port, PrometheusRegistry registry)
      throws IOException {
    Objects.requireNonNull(registry, "registry");
    HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 0);
    PrometheusTextFormatWriter writer = PrometheusTextFormatWriter.create();
    server.createContext("/", exchange -> handle(exchange, registry, writer));
    ExecutorService executor =
        Executors.newSingleThreadExecutor(runnable -> {
          Thread thread = new Thread(runnable, "ofc-metrics");
          thread.setDaemon(true);
          return thread;
        });
    server.setExecutor(executor);
    server.start();
    return new MetricsServer(server, executor);
  }

  /**
   * The bound port.
   *
   * @return the port
   */
  public int port() {
    return server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private static void handle(
      HttpExchange exchange, PrometheusRegistry registry, PrometheusTextFormatWriter writer)
      throws IOException {
    try (exchange) {
      String method = exchange.getRequestMethod();
      if (!PATH.equals(exchange.getRequestURI().getPath())) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      if (!"GET".equals(method) && !"HEAD".equals(method)) {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      ByteArrayOutputStream body = new ByteArrayOutputStream(16 * 1024);
      try {
        writer.write(body, registry.scrape());
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      exchange.getResponseHeaders().set("Content-Type", writer.getContentType());
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      if ("HEAD".equals(method)) {
        exchange.sendResponseHeaders(200, -1);
        return;
      }
      exchange.sendResponseHeaders(200, body.size());
      try (OutputStream out = exchange.getResponseBody()) {
        body.writeTo(out);
      }
    }
  }
}
