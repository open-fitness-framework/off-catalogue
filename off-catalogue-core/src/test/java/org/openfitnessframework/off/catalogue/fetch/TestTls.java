package org.openfitnessframework.off.catalogue.fetch;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * A throwaway TLS key and self-signed certificate made with the JDK's {@code keytool} at test time
 * (never committed), and an HTTPS server that uses it.
 *
 * @param keyStore the PKCS12 key store with the key and certificate
 * @param certificatePem the certificate as a PEM file
 */
public record TestTls(Path keyStore, Path certificatePem) {

  /** The password of the throwaway key store. */
  public static final String PASSWORD = "test-only";

  /**
   * Generates a key and a certificate for host names.
   *
   * @param dir where to write the key store and the PEM certificate
   * @param names DNS names of the certificate
   * @return the files
   * @throws IOException if keytool fails
   * @throws InterruptedException if interrupted
   */
  public static TestTls generate(Path dir, String... names)
      throws IOException, InterruptedException {
    Path store = dir.resolve("tls.p12");
    Path pem = dir.resolve("tls.pem");
    List<String> san = new ArrayList<>();
    for (String name : names) {
      san.add("dns:" + name);
    }
    keytool(
        "-genkeypair",
        "-alias",
        "tls",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=" + names[0],
        "-ext",
        "san=" + String.join(",", san),
        "-validity",
        "1",
        "-storetype",
        "PKCS12",
        "-keystore",
        store.toString(),
        "-storepass",
        PASSWORD,
        "-keypass",
        PASSWORD);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "tls",
        "-keystore",
        store.toString(),
        "-storepass",
        PASSWORD,
        "-file",
        pem.toString());
    return new TestTls(store, pem);
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output;
    try (InputStream out = process.getInputStream()) {
      output = new String(out.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    if (process.waitFor() != 0) {
      throw new IOException("keytool failed: " + output);
    }
  }

  /**
   * Starts an HTTPS server on the loopback interface with this key.
   *
   * @return the started server on a free port
   * @throws IOException if the server cannot start
   */
  public HttpsServer start() throws IOException {
    return start(keyStore, PASSWORD, InetAddress.getLoopbackAddress().getHostAddress(), 0);
  }

  /**
   * Starts an HTTPS server with a PKCS12 key store.
   *
   * @param keyStore the key store with one key entry
   * @param password its password
   * @param bind the interface
   * @param port the port, 0 for a free one
   * @return the started server
   * @throws IOException if the server cannot start
   */
  public static HttpsServer start(Path keyStore, String password, String bind, int port)
      throws IOException {
    try {
      KeyStore store = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(keyStore)) {
        store.load(in, password.toCharArray());
      }
      KeyManagerFactory kmf =
          KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(store, password.toCharArray());
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(kmf.getKeyManagers(), null, null);
      HttpsServer server = HttpsServer.create(new InetSocketAddress(bind, port), 0);
      server.setHttpsConfigurator(new HttpsConfigurator(context));
      server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
      server.start();
      return server;
    } catch (GeneralSecurityException e) {
      throw new IOException("Cannot load the test key store", e);
    }
  }
}
