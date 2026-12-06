package org.openfitnessframework.off.catalogue.store.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * A tiny path-style S3 for unit tests: PUT (with {@code If-None-Match: *} and aws-chunked bodies),
 * GET, HEAD, and switchable failures.
 */
final class FakeS3 implements AutoCloseable {

  enum Mode {
    NORMAL,
    ACCESS_DENIED,
    NO_SUCH_BUCKET,
    SLOW,
    SERVER_ERROR,
    PUT_CONFLICT,
    /** Ignores Content-MD5 and If-Match, like a store that does not check them. */
    IGNORE_CONDITIONS
  }

  private final HttpServer server;
  private final String bucket;
  final Map<String, byte[]> objects = new ConcurrentHashMap<>();
  volatile Mode mode = Mode.NORMAL;

  FakeS3(String bucket) throws IOException {
    this(bucket, 0);
  }

  FakeS3(String bucket, int port) throws IOException {
    this.bucket = bucket;
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.createContext("/", this::handle);
    server.start();
  }

  String endpoint() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getPath();
      String method = exchange.getRequestMethod();
      switch (mode) {
        case SLOW -> {
          sleep();
          error(exchange, 500, "SlowDown");
          return;
        }
        case ACCESS_DENIED -> {
          error(exchange, 403, "AccessDenied");
          return;
        }
        case SERVER_ERROR -> {
          error(exchange, 500, "InternalError");
          return;
        }
        case NO_SUCH_BUCKET -> {
          error(exchange, 404, "NoSuchBucket");
          return;
        }
        default -> {}
      }
      String prefix = "/" + bucket;
      if (path.equals(prefix) || path.equals(prefix + "/")) {
        exchange.sendResponseHeaders(200, -1);
        return;
      }
      if (!path.startsWith(prefix + "/")) {
        error(exchange, 404, "NoSuchBucket");
        return;
      }
      String key = path.substring(prefix.length() + 1);
      switch (method) {
        case "PUT" -> put(exchange, key);
        case "GET" -> get(exchange, key);
        case "HEAD" -> head(exchange, key);
        case "DELETE" -> {
          objects.remove(key);
          exchange.sendResponseHeaders(204, -1);
        }
        default -> error(exchange, 405, "MethodNotAllowed");
      }
    }
  }

  private void put(HttpExchange exchange, String key) throws IOException {
    byte[] body = exchange.getRequestBody().readAllBytes();
    String sha = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
    if (sha != null && sha.startsWith("STREAMING-")) {
      body = decodeChunked(body);
    }
    if (mode == Mode.PUT_CONFLICT) {
      objects.putIfAbsent(key, body);
      error(exchange, 409, "ConditionalRequestConflict");
      return;
    }
    if (mode != Mode.IGNORE_CONDITIONS) {
      String md5 = exchange.getRequestHeaders().getFirst("Content-MD5");
      if (md5 != null && !md5.equals(md5Base64(body))) {
        error(exchange, 400, "BadDigest");
        return;
      }
      String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
      if (ifMatch != null) {
        if (!objects.containsKey(key)) {
          error(exchange, 404, "NoSuchKey");
        } else {
          error(exchange, 412, "PreconditionFailed");
        }
        return;
      }
    }
    if ("*".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))
        && objects.putIfAbsent(key, body) != null) {
      error(exchange, 412, "PreconditionFailed");
      return;
    }
    objects.putIfAbsent(key, body);
    exchange.getResponseHeaders().add("ETag", "\"x\"");
    exchange.sendResponseHeaders(200, -1);
  }

  private void get(HttpExchange exchange, String key) throws IOException {
    byte[] body = objects.get(key);
    if (body == null) {
      error(exchange, 404, "NoSuchKey");
      return;
    }
    exchange.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    } catch (IOException e) {
      // client aborted
    }
  }

  private void head(HttpExchange exchange, String key) throws IOException {
    byte[] body = objects.get(key);
    if (body == null) {
      exchange.sendResponseHeaders(404, -1);
      return;
    }
    exchange.getResponseHeaders().add("Content-Length", String.valueOf(body.length));
    exchange.sendResponseHeaders(200, -1);
  }

  private static void error(HttpExchange exchange, int status, String code) throws IOException {
    if ("HEAD".equals(exchange.getRequestMethod())) {
      exchange.sendResponseHeaders(status, -1);
      return;
    }
    byte[] xml =
        ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>"
                + code
                + "</Code><Message>test</Message></Error>")
            .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/xml");
    exchange.sendResponseHeaders(status, xml.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(xml);
    }
  }

  private static String md5Base64(byte[] body) {
    try {
      return java.util.Base64.getEncoder()
          .encodeToString(java.security.MessageDigest.getInstance("MD5").digest(body));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void sleep() {
    try {
      Thread.sleep(2_000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Decodes an aws-chunked body: {@code <hex size>;chunk-signature=…\r\n<data>\r\n}…. */
  private static byte[] decodeChunked(byte[] body) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    InputStream in = new java.io.ByteArrayInputStream(body);
    while (true) {
      String header = line(in);
      int semicolon = header.indexOf(';');
      int size = Integer.parseInt(semicolon < 0 ? header : header.substring(0, semicolon), 16);
      if (size == 0) {
        return out.toByteArray();
      }
      out.write(in.readNBytes(size));
      line(in);
    }
  }

  private static String line(InputStream in) throws IOException {
    StringBuilder sb = new StringBuilder();
    int c;
    while ((c = in.read()) >= 0 && c != '\n') {
      if (c != '\r') {
        sb.append((char) c);
      }
    }
    return sb.toString();
  }
}
