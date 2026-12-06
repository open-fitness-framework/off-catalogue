package org.openfitnessframework.off.catalogue.fetch;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Extra CA certificates for JWKS fetches ({@code OFC_FETCH_CA_FILE}, PROJ-7 AC-17): PEM
 * certificates trusted in addition to the JDK's trust store. A file with private key material is
 * refused, so that a key can never be loaded by mistake.
 */
public final class TrustedCertificates {

  private TrustedCertificates() {}

  /**
   * Reads the CA file and builds a TLS socket factory that trusts its certificates and the JDK's.
   *
   * @param file the PEM file
   * @return the socket factory
   * @throws IllegalArgumentException if the file cannot be read, contains no certificate or
   *     contains private key material; the message names the problem, never the file content
   */
  public static SSLSocketFactory socketFactory(Path file) {
    List<X509Certificate> extra = read(file);
    try {
      KeyStore store = KeyStore.getInstance("PKCS12");
      store.load(null, null);
      int n = 0;
      for (X509Certificate certificate : jdkCertificates()) {
        store.setCertificateEntry("jdk-" + n++, certificate);
      }
      for (X509Certificate certificate : extra) {
        store.setCertificateEntry("extra-" + n++, certificate);
      }
      TrustManagerFactory factory =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      factory.init(store);
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, factory.getTrustManagers(), null);
      return context.getSocketFactory();
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("Cannot build the TLS trust store.", e);
    }
  }

  /**
   * Reads the certificates of a PEM file.
   *
   * @param file the file
   * @return at least one certificate
   * @throws IllegalArgumentException if the file cannot be read, contains no certificate or
   *     contains private key material
   */
  static List<X509Certificate> read(Path file) {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (IOException | SecurityException e) {
      throw new IllegalArgumentException("the file cannot be read");
    }
    String text = new String(bytes, StandardCharsets.ISO_8859_1).toUpperCase(Locale.ROOT);
    if (text.contains("PRIVATE KEY")) {
      throw new IllegalArgumentException("the file contains private key material");
    }
    if (!text.contains("-----BEGIN CERTIFICATE-----")) {
      throw new IllegalArgumentException("the file contains no PEM certificate");
    }
    Collection<? extends Certificate> certificates;
    try {
      certificates =
          CertificateFactory.getInstance("X.509")
              .generateCertificates(new ByteArrayInputStream(bytes));
    } catch (CertificateException e) {
      throw new IllegalArgumentException("the file contains no readable certificate");
    }
    List<X509Certificate> result = new ArrayList<>();
    for (Certificate certificate : certificates) {
      if (certificate instanceof X509Certificate x509) {
        result.add(x509);
      }
    }
    if (result.isEmpty()) {
      throw new IllegalArgumentException("the file contains no readable certificate");
    }
    return result;
  }

  private static List<X509Certificate> jdkCertificates() throws GeneralSecurityException {
    TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init((KeyStore) null);
    List<X509Certificate> result = new ArrayList<>();
    for (TrustManager manager : factory.getTrustManagers()) {
      if (manager instanceof X509TrustManager x509) {
        result.addAll(List.of(x509.getAcceptedIssuers()));
      }
    }
    return result;
  }
}
