package org.openfitnessframework.off.catalogue.preview;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.openfitnessframework.off.catalogue.examples.Examples;
import org.openfitnessframework.off.catalogue.examples.IssuerHost;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.StoreRequest;

/**
 * Stores the vendored specification examples directly through the core, as the preview has no
 * gateway and no issuer key hosts: the definitions and profiles through the publication checks, the
 * reports signed at load time (as PROJ-11 does) and ingested with an issuer key lookup that answers
 * from the examples' public keys, and each example's trust policy as a {@code configuration}
 * artifact under its id from {@code artifacts.json}.
 */
final class PreviewData {

  /** The publisher of the preview data; its label is shown as "Published by". */
  static final Publisher PUBLISHER = new Publisher("preview", "OFF specification examples");

  /** How many artifacts were stored, by kind. */
  record Counts(int definitions, int profiles, int reports, int configurations) {}

  private PreviewData() {}

  /**
   * Stores the examples.
   *
   * @param dataSource the migrated database
   * @param blobs the blob store
   * @param examplesDir the vendored examples ({@code vendor/off-specification/examples})
   * @param tempDir temporary files of the store
   * @return what was stored
   */
  static Counts load(DataSource dataSource, BlobStore blobs, Path examplesDir, Path tempDir) {
    Examples examples = Examples.read(examplesDir);
    Clock clock = Clock.systemUTC();
    ArtifactStore store = new ArtifactStore(dataSource, blobs, clock, tempDir);
    DocumentPublication publication = new DocumentPublication(store);
    for (Examples.Document definition : examples.definitions()) {
      publication.publishDefinition(PUBLISHER, definition.bytes(), definition.digest());
    }
    for (Examples.Document profile : examples.profiles()) {
      publication.publishProfile(PUBLISHER, profile.bytes(), profile.digest());
    }
    Map<String, byte[]> jwks = IssuerHost.documents(examples);
    IssuerKeys keys =
        new IssuerKeys(issuer -> jwks(jwks, issuer), clock, IssuerKeys.Settings.DEFAULTS);
    ReportIngest ingest = new ReportIngest(store, new ReportRecords(dataSource), keys, clock);
    for (Examples.Report report : examples.reports()) {
      ingest.ingest(PUBLISHER, report.sign(), null);
    }
    int configurations = 0;
    for (Examples.Example example : examples.examples()) {
      for (Examples.Artifact artifact : example.artifacts()) {
        if (!artifact.path().endsWith("trust-policy.json")) {
          continue;
        }
        byte[] bytes = read(example.dir().resolve(artifact.path()));
        try {
          store.store(
              PUBLISHER,
              new StoreRequest(
                  "configuration", "application/json", artifact.id(), artifact.digest()),
              new ByteArrayInputStream(bytes));
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        configurations++;
      }
    }
    return new Counts(
        examples.definitions().size(),
        examples.profiles().size(),
        examples.reports().size(),
        configurations);
  }

  /** The JWKS of an example issuer, keyed like {@link IssuerHost#documents}. */
  private static byte[] jwks(Map<String, byte[]> documents, String issuer) throws FetchException {
    URI uri = URI.create(issuer);
    String path = uri.getRawPath();
    String key =
        String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT)
            + (path == null || path.isEmpty() ? "/" : path);
    byte[] document = documents.get(key);
    if (document == null) {
      throw new FetchException("status 404");
    }
    return document;
  }

  private static byte[] read(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
