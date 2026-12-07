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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A tiny path-style S3 for unit tests: PUT (with {@code If-None-Match: *} and aws-chunked bodies),
 * GET, HEAD, DELETE, a versioned bucket (version listing, delete markers, deletes of one version)
 * and switchable failures.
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
    IGNORE_CONDITIONS,
    /** Answers the version listing with 501 Not Implemented. */
    NO_VERSIONING,
    /** Accepts deletes of a version but keeps the version. */
    KEEP_VERSIONS
  }

  private final HttpServer server;
  private final String bucket;
  final Map<String, byte[]> objects = new ConcurrentHashMap<>();
  volatile Mode mode = Mode.NORMAL;

  /**
   * Per key the ids of its versions and delete markers (markers start with {@code m}), oldest
   * first.
   */
  final Map<String, List<String>> versions = new ConcurrentHashMap<>();

  /** The delete requests with a version id that bypassed governance retention. */
  final List<String> bypassed = new CopyOnWriteArrayList<>();

  private final AtomicInteger nextVersion = new AtomicInteger();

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
      String query = exchange.getRequestURI().getRawQuery();
      if ((path.equals(prefix) || path.equals(prefix + "/"))
          && "GET".equals(method)
          && query != null
          && query.contains("versions")) {
        listVersions(exchange, parameter(query, "prefix"));
        return;
      }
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
        case "DELETE" ->
            delete(exchange, key, query == null ? null : parameter(query, "versionId"));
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
    boolean created = objects.putIfAbsent(key, body) == null;
    if (!created && "*".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
      error(exchange, 412, "PreconditionFailed");
      return;
    }
    if (created) {
      versions
          .computeIfAbsent(key, k -> new CopyOnWriteArrayList<>())
          .add("v" + nextVersion.incrementAndGet());
    }
    exchange.getResponseHeaders().add("ETag", "\"x\"");
    exchange.sendResponseHeaders(200, -1);
  }

  /** Adds a version of {@code key} without going through HTTP, like a racing upload. */
  void addVersion(String key, byte[] body) {
    objects.put(key, body);
    versions
        .computeIfAbsent(key, k -> new CopyOnWriteArrayList<>())
        .add("v" + nextVersion.incrementAndGet());
  }

  private void delete(HttpExchange exchange, String key, @Nullable String versionId)
      throws IOException {
    List<String> ids = versions.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>());
    if (versionId == null) {
      // A versioned bucket only adds a delete marker
      objects.remove(key);
      ids.add("m" + nextVersion.incrementAndGet());
    } else {
      if ("true"
          .equals(exchange.getRequestHeaders().getFirst("x-amz-bypass-governance-retention"))) {
        bypassed.add(versionId);
      }
      if (mode != Mode.KEEP_VERSIONS) {
        ids.remove(versionId);
        if (ids.stream().noneMatch(id -> id.startsWith("v"))) {
          objects.remove(key);
        }
      }
    }
    exchange.sendResponseHeaders(204, -1);
  }

  private void listVersions(HttpExchange exchange, @Nullable String prefix) throws IOException {
    if (mode == Mode.NO_VERSIONING) {
      error(exchange, 501, "NotImplemented");
      return;
    }
    StringBuilder xml =
        new StringBuilder(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListVersionsResult><Name>"
                + bucket
                + "</Name><IsTruncated>false</IsTruncated>");
    List<String> keys = new ArrayList<>(versions.keySet());
    keys.sort(null);
    for (String key : keys) {
      if (prefix != null && !key.startsWith(prefix)) {
        continue;
      }
      for (String id : versions.getOrDefault(key, List.of())) {
        String element = id.startsWith("m") ? "DeleteMarker" : "Version";
        xml.append('<')
            .append(element)
            .append("><Key>")
            .append(key)
            .append("</Key><VersionId>")
            .append(id)
            .append("</VersionId><IsLatest>false</IsLatest></")
            .append(element)
            .append('>');
      }
    }
    xml.append("</ListVersionsResult>");
    byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/xml");
    exchange.sendResponseHeaders(200, body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }

  private static @Nullable String parameter(String query, String name) {
    for (String pair : query.split("&", -1)) {
      int equals = pair.indexOf('=');
      String key = equals < 0 ? pair : pair.substring(0, equals);
      if (key.equals(name)) {
        return equals < 0
            ? ""
            : java.net.URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
      }
    }
    return null;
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
