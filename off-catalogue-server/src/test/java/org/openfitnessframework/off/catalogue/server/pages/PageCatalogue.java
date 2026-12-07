package org.openfitnessframework.off.catalogue.server.pages;

import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.measurementDefinition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.publication.PublicationRejectedException;
import org.openfitnessframework.off.catalogue.search.DefinitionSearch;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.server.ArtifactRoutes;
import org.openfitnessframework.off.catalogue.server.CatalogueServer;
import org.openfitnessframework.off.catalogue.server.DefinitionRoutes;
import org.openfitnessframework.off.catalogue.server.IssuerRoutes;
import org.openfitnessframework.off.catalogue.server.OpenApiDocument;
import org.openfitnessframework.off.catalogue.server.PublicUrls;
import org.openfitnessframework.off.catalogue.server.SearchRoutes;
import org.openfitnessframework.off.catalogue.server.TestHealth;
import org.openfitnessframework.off.catalogue.server.dcat.DcatView;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.Withdrawals;

/**
 * An OFC in the process with the pages, the DCAT view and the read API, holding a fixed set of
 * artifacts for the page tests: definitions (one with markup in its texts, one withdrawn, one
 * deleted), a profile pinning them, reports (two equivocating variants, one naming a held evidence
 * object), an issuer with {@code &} and non-ASCII characters in its URI, a publisher without a
 * label. Keys are generated at test time.
 */
final class PageCatalogue implements AutoCloseable {

  static final Publisher LABELLED = new Publisher("pipeline-sub-7f3a", "Pipeline Lab");
  static final Publisher UNLABELLED = new Publisher("anonymous-sub-91c2", null);
  static final String ISSUER = "https://issuer.test/jwks";
  static final String ODD_ISSUER = "https://issuer.test/k?a=1&b=z%C3%BCrich";
  static final String ASSET = "https://data.example/buildings";
  static final String CHECK = "https://defs.example/check";
  static final String MEASURE = "https://defs.example/measure";
  static final String MARKUP = "https://defs.example/markup";
  static final String GONE = "https://defs.example/gone";
  static final String PROFILE = "https://profiles.example/planning";
  static final String PURPOSE = "https://purposes.example/planning";
  static final String SCRIPT = "<script>alert(1)</script>";
  static final String IMG = "<img src=x onerror=alert(2)>";

  /** The digest the fixture payloads pin for the method and the evidence (not held). */
  static final String UNHELD = "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d";

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private final EmbeddedPostgres postgres;
  private final HikariDataSource pool;
  private final Javalin app;
  private final Path dir;

  final String check1;
  final String check2;
  final String measure;
  final String markup;
  final String gone;
  final String profile;
  final String evidence;
  final String deletedEvidence;
  final String positive;
  final String variantA;
  final String variantB;
  final String odd;
  final String large;
  final String unlabelledDefinition;

  /** A clock that moves one second on every read, so that stored times differ. */
  private static final class TickingClock extends Clock {
    private Instant now = Instant.parse("2026-12-06T12:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public synchronized Instant instant() {
      now = now.plusSeconds(1);
      return now;
    }
  }

  PageCatalogue(OperatorSettings operator, @Nullable String baseUrl) throws Exception {
    dir = Files.createTempDirectory("ofc-pages");
    postgres = EmbeddedPostgres.builder().start();
    pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres",
                "postgres",
                null));
    Migrations.migrate(pool);
    Clock clock = new TickingClock();
    FileBlobStore blobs = new FileBlobStore(Files.createDirectories(dir.resolve("blobs")));
    ArtifactStore store =
        new ArtifactStore(pool, blobs, clock, Files.createDirectories(dir.resolve("tmp")));
    TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");
    TestReports.IssuerKey oddKey = TestReports.generate("https://issuer.test/keys/odd-1");
    Map<String, byte[]> jwks =
        Map.of(ISSUER, TestReports.jwksOf(key), ODD_ISSUER, TestReports.jwksOf(oddKey));
    IssuerKeys keys =
        new IssuerKeys(
            issuer -> {
              byte[] document = jwks.get(issuer);
              if (document == null) {
                throw new FetchException("status 404");
              }
              return document;
            },
            Clock.systemUTC(),
            IssuerKeys.Settings.DEFAULTS);
    ReportRecords records = new ReportRecords(pool);
    ReportIngest ingest = new ReportIngest(store, records, keys, clock);
    DocumentPublication publication = new DocumentPublication(store);

    // Definitions
    check1 = publish(publication, definition(CHECK, "1"));
    check2 = publish(publication, definition(CHECK, "2"));
    measure = publish(publication, measurementDefinition(MEASURE, "1"));
    String markupDocument =
        definition(MARKUP, "1")
            .replace("\"name\":\"Check 1\"", "\"name\":\"Markup " + jsonEscape(SCRIPT) + "\"")
            .replace(
                "\"interpretation\":\"Passes if the data conforms.\"",
                "\"interpretation\":\"" + jsonEscape(IMG) + "\"");
    markup = publish(publication, markupDocument);
    gone = publish(publication, definition(GONE, "1"));
    unlabelledDefinition =
        publication
            .publishDefinition(
                UNLABELLED, bytes(definition("https://defs.example/unlabelled", "1")), null)
            .digest()
            .hex();

    // A profile pinning the check, the markup definition and the one deleted below (EC-5)
    profile =
        publication
            .publishProfile(
                LABELLED,
                bytes(
                    profile(
                        PROFILE,
                        "1",
                        PURPOSE,
                        List.of(
                            requirement("dataset", CHECK, check1, "{\"dataset\":\"x\"}"),
                            requirement("markup", MARKUP, markup, "{\"note\":\"" + "<b>" + "\"}"),
                            requirement("gone", GONE, gone, "{}")))),
                null)
            .digest()
            .hex();

    // Evidence: one held, one deleted
    byte[] log = bytes("{\"lines\":[\"ok\"]}");
    evidence =
        store
            .store(
                LABELLED,
                new StoreRequest("evidence", "application/json", null, null),
                new ByteArrayInputStream(log))
            .digest()
            .hex();
    deletedEvidence =
        store
            .store(
                LABELLED,
                new StoreRequest("evidence", "application/json", null, null),
                new ByteArrayInputStream(bytes("{\"lines\":[\"personal\"]}")))
            .digest()
            .hex();

    // Reports
    SearchFixtures.Subject s1 = SearchFixtures.Subject.of(ASSET, "s1");
    String withEvidence =
        new String(
                payload(
                    ISSUER,
                    "https://issuer.test/r/1",
                    s1,
                    List.of(record("a", CHECK, check1, "{\"dataset\":\"x\"}", "earl:passed"))),
                StandardCharsets.UTF_8)
            // the evidence names the held object; the method keeps the digest nobody holds (EC-7)
            .replace(
                "\"resource\":{\"id\":\"https://validator.example/runs/8812/log.json\","
                    + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + UNHELD,
                "\"resource\":{\"id\":\"https://validator.example/runs/8812/log.json\","
                    + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + evidence);
    positive =
        ingest
            .ingest(LABELLED, TestReports.sign(key, bytes(withEvidence)), null)
            .artifact()
            .digest()
            .hex();
    variantA =
        report(
            ingest,
            key,
            ISSUER,
            "https://issuer.test/r/2",
            s1,
            record("a", CHECK, check1, "{\"dataset\":\"a\"}", "earl:passed"));
    variantB =
        report(
            ingest,
            key,
            ISSUER,
            "https://issuer.test/r/2",
            s1,
            record("a", CHECK, check1, "{\"dataset\":\"b\"}", "earl:failed"));
    odd =
        report(
            ingest,
            oddKey,
            ODD_ISSUER,
            "https://issuer.test/r/odd",
            SearchFixtures.Subject.of(ASSET, "s2"),
            measurement("m", measure, "0.973", "1312"));
    // EC-4: a report whose JWS is close to 1 MiB; LARGE_END marks the end of its payload
    String filler = "x".repeat(LARGE_FILLER);
    large =
        report(
            ingest,
            oddKey,
            ODD_ISSUER,
            "https://issuer.test/r/large",
            SearchFixtures.Subject.of(ASSET, "s3"),
            measurement("big", measure, "1", filler + LARGE_END));

    // PROJ-12: a withdrawn definition version and two legal deletions
    Withdrawals withdrawals = new Withdrawals(pool, clock);
    withdrawals.withdraw(LABELLED.sub(), Sha256.parse(check2).orElseThrow());
    LegalDeletion deletion = new LegalDeletion(pool, clock);
    deletion.delete(Sha256.parse(gone).orElseThrow(), DeletionReason.COPYRIGHT, blobs);
    deletion.delete(
        Sha256.parse(deletedEvidence).orElseThrow(), DeletionReason.PERSONAL_DATA, blobs);

    PublicUrls urls = PublicUrls.of(baseUrl);
    ArtifactRoutes artifacts = new ArtifactRoutes(store, urls, records);
    IssuerRoutes issuers = new IssuerRoutes(new IssuerDirectory(pool), urls);
    SearchRoutes search = new SearchRoutes(new ReportSearch(pool), new ProfileSearch(pool), urls);
    DefinitionRoutes definitions = new DefinitionRoutes(new DefinitionSearch(pool), urls);
    PageRoutes pages = new PageRoutes(store, records, search, definitions, issuers, urls, operator);
    DcatView dcat = new DcatView(urls.base(), operator);
    app =
        CatalogueServer.create(
                "127.0.0.1",
                0,
                TestHealth.alwaysReady(),
                OpenApiDocument.load(),
                routes -> {
                  artifacts.register(routes);
                  issuers.register(routes);
                  search.register(routes);
                  definitions.register(routes);
                  pages.register(routes);
                  dcat.register(routes);
                })
            .start();
  }

  private static String publish(DocumentPublication publication, String document) {
    String hex;
    try {
      hex = publication.publishDefinition(LABELLED, bytes(document), null).digest().hex();
    } catch (PublicationRejectedException e) {
      throw new IllegalStateException(document + " " + e.violations(), e);
    }
    if (!hex.equals(digest(document))) {
      throw new IllegalStateException("digest");
    }
    return hex;
  }

  /** The size of the filler that brings the large report's JWS close to 1 MiB. */
  static final int LARGE_FILLER = 760_000;

  /** The text at the end of the large report's details. */
  static final String LARGE_END = "end-of-large-report";

  /** A measurement record with a decimal value, its unit and the execution status. */
  private static String measurement(
      String id, String definitionDigest, String value, String detail) {
    return "{\"id\":\""
        + id
        + "\",\"kind\":\"measurement\",\"definition\":{\"id\":\""
        + MEASURE
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + definitionDigest
        + "\"}},\"parameters\":{},\"executionStatus\":\"completed\","
        + "\"value\":{\"type\":\"decimal\",\"value\":\""
        + value
        + "\",\"unit\":\"http://qudt.org/vocab/unit/UNITLESS\"},"
        + "\"details\":{\"rasterCount\":\""
        + detail
        + "\"},\"evidence\":[\"log\"],\"limitations\":[]}";
  }

  private static String report(
      ReportIngest ingest,
      TestReports.IssuerKey key,
      String issuer,
      String id,
      SearchFixtures.Subject subject,
      String... records) {
    byte[] jws = TestReports.sign(key, payload(issuer, id, subject, List.of(records)));
    return ingest.ingest(LABELLED, jws, null).artifact().digest().hex();
  }

  static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String jsonEscape(String text) {
    return text.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  /**
   * GET without following redirects.
   *
   * @param pathAndQuery the raw path and query
   * @param headers header name and value pairs
   * @return the response
   */
  HttpResponse<String> get(String pathAndQuery, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + pathAndQuery))
            .timeout(Duration.ofSeconds(20))
            .GET();
    if (headers.length > 0) {
      request.headers(headers);
    }
    return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  /**
   * GET returning the bytes.
   *
   * @param pathAndQuery the raw path and query
   * @return the response
   */
  HttpResponse<byte[]> getBytes(String pathAndQuery) throws IOException, InterruptedException {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + pathAndQuery))
            .timeout(Duration.ofSeconds(20))
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofByteArray());
  }

  @Override
  public void close() throws IOException {
    app.stop();
    pool.close();
    postgres.close();
    try (var files = Files.walk(dir)) {
      files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    }
  }
}
