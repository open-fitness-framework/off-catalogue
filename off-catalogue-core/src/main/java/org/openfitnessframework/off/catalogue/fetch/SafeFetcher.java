package org.openfitnessframework.off.catalogue.fetch;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;

/**
 * Fetches one document with the network controls of Section 13. The host is resolved once, every
 * resolved address is checked, and the socket is opened to a checked address by this class itself,
 * so that a second DNS answer can never redirect the connection; for {@code https} the TLS
 * handshake still uses the host name (SNI, certificate check). A minimal HTTP/1.1 {@code GET}:
 * {@code Connection: close}, identity encoding, {@code Content-Length}, chunked or read to the end;
 * at most {@link FetchPolicy#MAX_REDIRECTS} redirects, each checked by the same rules; the size and
 * time limits of the {@link FetchPolicy} for the whole fetch.
 */
public final class SafeFetcher {

  /** Resolves a host name or IP literal to its addresses. */
  @FunctionalInterface
  public interface Resolver {
    /**
     * Resolves a host.
     *
     * @param host host name or IP literal (IPv6 without brackets)
     * @return its addresses
     * @throws IOException if the host cannot be resolved
     */
    InetAddress[] resolve(String host) throws IOException;
  }

  private static final int MAX_LINE = 8 * 1024;
  private static final int MAX_HEADER_BYTES = 16 * 1024;
  private static final Pattern STATUS_LINE = Pattern.compile("HTTP/1\\.[01] ([0-9]{3})(?: .*)?");
  private static final Pattern CHUNK_SIZE = Pattern.compile("([0-9A-Fa-f]{1,8})[ \\t]*(?:;.*)?");

  private final FetchPolicy policy;
  private final Resolver resolver;
  private final SSLSocketFactory tls;

  /**
   * Creates a fetcher with the system resolver and the JDK's default trust store.
   *
   * @param policy allowlist and limits
   */
  public SafeFetcher(FetchPolicy policy) {
    this(policy, InetAddress::getAllByName, (SSLSocketFactory) SSLSocketFactory.getDefault());
  }

  /**
   * Creates a fetcher.
   *
   * @param policy allowlist and limits
   * @param resolver resolves host names
   * @param tls creates TLS sockets (trust store)
   */
  public SafeFetcher(FetchPolicy policy, Resolver resolver, SSLSocketFactory tls) {
    this.policy = Objects.requireNonNull(policy, "policy");
    this.resolver = Objects.requireNonNull(resolver, "resolver");
    this.tls = Objects.requireNonNull(tls, "tls");
  }

  /**
   * The policy of this fetcher.
   *
   * @return allowlist and limits
   */
  public FetchPolicy policy() {
    return policy;
  }

  /**
   * Fetches a document.
   *
   * @param url the URL
   * @param plainHttp whether plain HTTP is allowed for allowlisted hosts (gateway JWKS only)
   * @return the body of the {@code 200} response
   * @throws FetchException if the fetch fails or a control refuses it
   */
  public byte[] fetch(URI url, boolean plainHttp) throws FetchException {
    return fetchDocument(url, plainHttp).body();
  }

  /** A fetched document: the body of the {@code 200} response and its media type. */
  public static final class Document {
    private final byte[] body;
    private final @Nullable String contentType;

    /**
     * Creates the document.
     *
     * @param body the bytes
     * @param contentType the {@code Content-Type} header, or null if there was none
     */
    public Document(byte[] body, @Nullable String contentType) {
      this.body = body.clone();
      this.contentType = contentType;
    }

    /**
     * The body.
     *
     * @return a copy of the bytes
     */
    public byte[] body() {
      return body.clone();
    }

    /**
     * The {@code Content-Type} header.
     *
     * @return the header value, or null if there was none
     */
    public @Nullable String contentType() {
      return contentType;
    }
  }

  /**
   * Fetches a document with its media type.
   *
   * @param url the URL
   * @param plainHttp whether plain HTTP is allowed for allowlisted hosts (gateway JWKS only)
   * @return the body and {@code Content-Type} of the {@code 200} response
   * @throws FetchException if the fetch fails or a control refuses it
   */
  public Document fetchDocument(URI url, boolean plainHttp) throws FetchException {
    long deadline = System.nanoTime() + policy.timeout().toNanos();
    URI current = policy.check(url, plainHttp);
    for (int redirects = 0; ; redirects++) {
      Response response = request(current, deadline);
      if (isRedirect(response.status())) {
        if (redirects >= FetchPolicy.MAX_REDIRECTS) {
          throw new FetchException("too many redirects");
        }
        String location = response.location();
        if (location == null) {
          throw new FetchException("redirect without location");
        }
        URI next;
        try {
          next = current.resolve(new URI(location.trim()));
        } catch (URISyntaxException | IllegalArgumentException e) {
          throw new FetchException("invalid redirect location");
        }
        current = policy.check(next, plainHttp);
        continue;
      }
      int status = response.status();
      if (status != 200) {
        throw new FetchException("status " + status, isTemporaryStatus(status));
      }
      return new Document(response.body(), response.contentType());
    }
  }

  /** {@code 5xx}, {@code 429} and {@code 408}: the server may answer differently later. */
  private static boolean isTemporaryStatus(int status) {
    return status >= 500 || status == 429 || status == 408;
  }

  private static boolean isRedirect(int status) {
    return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
  }

  private static final class Response {
    private final int status;
    private final @Nullable String location;
    private final byte[] body;
    private final @Nullable String contentType;

    Response(int status, @Nullable String location, byte[] body, @Nullable String contentType) {
      this.status = status;
      this.location = location;
      this.body = body;
      this.contentType = contentType;
    }

    @Nullable String contentType() {
      return contentType;
    }

    int status() {
      return status;
    }

    @Nullable String location() {
      return location;
    }

    byte[] body() {
      return body;
    }
  }

  private Response request(URI uri, long deadline) throws FetchException {
    boolean https = "https".equals(uri.getScheme());
    String host = bare(Objects.requireNonNull(uri.getHost()));
    int port = uri.getPort() == -1 ? (https ? 443 : 80) : uri.getPort();
    InetAddress[] addresses = resolve(host, deadline);
    if (!policy.isAllowed(host)) {
      for (InetAddress address : addresses) {
        if (AddressRules.isBlocked(address)) {
          throw new FetchException("address refused");
        }
      }
    }
    try (Socket socket = connect(addresses, port, deadline)) {
      Socket channel = socket;
      if (https) {
        SSLSocket ssl = (SSLSocket) tls.createSocket(socket, host, port, true);
        SSLParameters parameters = ssl.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        if (!isIpLiteral(host)) {
          parameters.setServerNames(List.of(new SNIHostName(host)));
        }
        ssl.setSSLParameters(parameters);
        ssl.setSoTimeout(remainingMillis(deadline));
        ssl.startHandshake();
        channel = ssl;
      }
      OutputStream out = channel.getOutputStream();
      out.write(requestBytes(uri));
      out.flush();
      return readResponse(new BufferedInputStream(new DeadlineInputStream(channel, deadline)));
    } catch (SocketTimeoutException e) {
      throw FetchException.temporary("time limit exceeded");
    } catch (SSLException e) {
      throw FetchException.temporary("TLS failed");
    } catch (IOException e) {
      throw FetchException.temporary("connection failed");
    }
  }

  private static String bare(String host) {
    return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
  }

  private static boolean isIpLiteral(String host) {
    return host.indexOf(':') >= 0 || host.matches("[0-9.]+");
  }

  private InetAddress[] resolve(String host, long deadline) throws FetchException {
    FutureTask<InetAddress[]> task = new FutureTask<>(() -> resolver.resolve(host));
    Thread.ofVirtual().name("ofc-fetch-resolve").start(task);
    InetAddress[] addresses;
    try {
      addresses = task.get(remainingNanos(deadline), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      task.cancel(true);
      throw FetchException.temporary("time limit exceeded");
    } catch (ExecutionException e) {
      throw FetchException.temporary("host not found");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw FetchException.temporary("interrupted");
    }
    if (addresses == null || addresses.length == 0) {
      throw FetchException.temporary("host not found");
    }
    return addresses;
  }

  private static Socket connect(InetAddress[] addresses, int port, long deadline)
      throws FetchException {
    for (InetAddress address : addresses) {
      Socket socket = new Socket();
      try {
        socket.connect(new InetSocketAddress(address, port), remainingMillis(deadline));
        return socket;
      } catch (IOException e) {
        try {
          socket.close();
        } catch (IOException ignored) {
          // nothing to release
        }
        if (remainingNanos(deadline) <= 0) {
          throw FetchException.temporary("time limit exceeded");
        }
      }
    }
    throw FetchException.temporary("connection failed");
  }

  private static long remainingNanos(long deadline) {
    return deadline - System.nanoTime();
  }

  private static int remainingMillis(long deadline) throws SocketTimeoutException {
    long millis = TimeUnit.NANOSECONDS.toMillis(remainingNanos(deadline));
    if (millis <= 0) {
      throw new SocketTimeoutException();
    }
    return (int) Math.min(Integer.MAX_VALUE, millis);
  }

  private static byte[] requestBytes(URI uri) {
    String path = uri.getRawPath();
    String query = uri.getRawQuery();
    String target =
        (path == null || path.isEmpty() ? "/" : path) + (query == null ? "" : "?" + query);
    String request =
        "GET "
            + target
            + " HTTP/1.1\r\n"
            + "Host: "
            + uri.getRawAuthority()
            + "\r\n"
            + "Accept: application/jwk-set+json, application/json\r\n"
            + "Accept-Encoding: identity\r\n"
            + "User-Agent: off-catalogue\r\n"
            + "Connection: close\r\n\r\n";
    return request.getBytes(StandardCharsets.US_ASCII);
  }

  private Response readResponse(InputStream in) throws IOException, FetchException {
    int[] headerBudget = {MAX_HEADER_BYTES};
    String statusLine = readLine(in, headerBudget);
    Matcher matcher = STATUS_LINE.matcher(statusLine);
    if (!matcher.matches()) {
      throw new FetchException("invalid HTTP response");
    }
    int status = Integer.parseInt(matcher.group(1));
    Map<String, String> headers = new HashMap<>();
    while (true) {
      String line = readLine(in, headerBudget);
      if (line.isEmpty()) {
        break;
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new FetchException("invalid HTTP response");
      }
      String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
      String value = line.substring(colon + 1).trim();
      String previous = headers.putIfAbsent(name, value);
      if (previous != null && !previous.equals(value)) {
        if (name.equals("content-length") || name.equals("location")) {
          throw new FetchException("invalid HTTP response");
        }
        headers.put(name, previous + ", " + value);
      }
    }
    if (isRedirect(status)) {
      return new Response(status, headers.get("location"), new byte[0], null);
    }
    if (status != 200) {
      return new Response(status, null, new byte[0], null);
    }
    String encoding = headers.get("content-encoding");
    if (encoding != null && !encoding.equalsIgnoreCase("identity")) {
      throw new FetchException("encoded response");
    }
    String transfer = headers.get("transfer-encoding");
    byte[] body;
    if (transfer != null) {
      if (!transfer.equalsIgnoreCase("chunked")) {
        throw new FetchException("unsupported transfer encoding");
      }
      body = readChunked(in);
    } else if (headers.containsKey("content-length")) {
      body = readLength(in, headers.get("content-length"));
    } else {
      body = readToEnd(in);
    }
    return new Response(status, null, body, headers.get("content-type"));
  }

  private byte[] readLength(InputStream in, @Nullable String value)
      throws IOException, FetchException {
    long length;
    try {
      length = Long.parseLong(Objects.requireNonNull(value));
    } catch (NumberFormatException e) {
      throw new FetchException("invalid HTTP response");
    }
    if (length < 0) {
      throw new FetchException("invalid HTTP response");
    }
    if (length > policy.maxBytes()) {
      throw new FetchException("response too large");
    }
    byte[] body = in.readNBytes((int) length);
    if (body.length < length) {
      throw FetchException.temporary("truncated response");
    }
    return body;
  }

  private byte[] readToEnd(InputStream in) throws IOException, FetchException {
    byte[] body = in.readNBytes(policy.maxBytes() + 1);
    if (body.length > policy.maxBytes()) {
      throw new FetchException("response too large");
    }
    return body;
  }

  private byte[] readChunked(InputStream in) throws IOException, FetchException {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    int[] lineBudget = {MAX_HEADER_BYTES};
    while (true) {
      Matcher size = CHUNK_SIZE.matcher(readLine(in, lineBudget));
      if (!size.matches()) {
        throw new FetchException("invalid chunked response");
      }
      long length = Long.parseLong(size.group(1), 16);
      if (length == 0) {
        // Trailers until the empty line
        while (!readLine(in, lineBudget).isEmpty()) {
          // ignored
        }
        return body.toByteArray();
      }
      if (body.size() + length > policy.maxBytes()) {
        throw new FetchException("response too large");
      }
      byte[] chunk = in.readNBytes((int) length);
      if (chunk.length < length) {
        throw FetchException.temporary("truncated response");
      }
      body.write(chunk);
      if (!readLine(in, lineBudget).isEmpty()) {
        throw new FetchException("invalid chunked response");
      }
      lineBudget[0] = MAX_HEADER_BYTES;
    }
  }

  /** One line ending in CRLF (or LF), ASCII, within the remaining header budget. */
  private static String readLine(InputStream in, int[] budget) throws IOException, FetchException {
    StringBuilder line = new StringBuilder();
    while (true) {
      int b = in.read();
      if (b < 0) {
        throw FetchException.temporary("truncated response");
      }
      if (--budget[0] < 0 || line.length() > MAX_LINE) {
        throw new FetchException("response headers too large");
      }
      if (b == '\n') {
        int end = line.length();
        if (end > 0 && line.charAt(end - 1) == '\r') {
          line.setLength(end - 1);
        }
        return line.toString();
      }
      line.append((char) b);
    }
  }

  /** Sets the socket's read timeout to the time left before every read. */
  private static final class DeadlineInputStream extends InputStream {
    private final Socket socket;
    private final InputStream in;
    private final long deadline;

    DeadlineInputStream(Socket socket, long deadline) throws IOException {
      this.socket = socket;
      this.in = socket.getInputStream();
      this.deadline = deadline;
    }

    @Override
    public int read() throws IOException {
      socket.setSoTimeout(remainingMillis(deadline));
      return in.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      socket.setSoTimeout(remainingMillis(deadline));
      return in.read(b, off, len);
    }
  }
}
