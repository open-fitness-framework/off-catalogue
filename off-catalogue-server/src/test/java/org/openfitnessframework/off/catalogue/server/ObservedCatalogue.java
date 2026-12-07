package org.openfitnessframework.off.catalogue.server;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import org.openfitnessframework.off.catalogue.db.Migrations;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.fetch.FetchPolicy;
import org.openfitnessframework.off.catalogue.fetch.SafeFetcher;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.GatewaySettings;
import org.openfitnessframework.off.catalogue.server.gateway.TestGateway;
import org.openfitnessframework.off.catalogue.server.gateway.TokenVerifier;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.MeteredBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * PROJ-13 test fixture: the API with uploads, publications, report ingest, search and the gateway,
 * on embedded PostgreSQL and the file blob store; the blob store can be made to fail unexpectedly.
 */
final class ObservedCatalogue implements AutoCloseable {

  static final String ISS = "https://gateway.test/";
  static final String AUD = "off-catalogue";
  static final String ISSUER = "https://issuer.test/jwks";
  static final String UNIT = "http://qudt.org/vocab/unit/PERCENT";

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private static final AtomicInteger DATABASES = new AtomicInteger();

  private final EmbeddedPostgres postgres;
  private final TestGateway gateway;
  private final HikariDataSource pool;
  private final JwksCache cache;
  private final Javalin app;
  private final Map<String, byte[]> issuerJwks = new ConcurrentHashMap<>();

  /** The issuer key that signs the test reports. */
  final TestReports.IssuerKey key = TestReports.generate("https://issuer.test/keys/1");

  /** Set to make every blob store write fail with an unexpected exception. */
  volatile boolean explode;

  ObservedCatalogue(Path blobs, Path temp) throws Exception {
    postgres = EmbeddedPostgres.builder().start();
    gateway = new TestGateway();
    int jwksPort = gateway.start("127.0.0.1", 0);
    gateway.serve(gateway.jwks(TestGateway.EC_KID, TestGateway.RSA_KID));
    String name = "observed_" + DATABASES.incrementAndGet();
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    pool =
        Database.pool(
            new DatabaseSettings(
                "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name,
                "postgres",
                null));
    Migrations.migrate(pool);
    BlobStore blobStore = new MeteredBlobStore(new Exploding(new FileBlobStore(blobs)));
    ArtifactStore store = new ArtifactStore(pool, blobStore, Clock.systemUTC(), temp);
    URI jwks = URI.create("http://127.0.0.1:" + jwksPort + "/jwks.json");
    GatewaySettings settings =
        new GatewaySettings(ISS, AUD, jwks, "roles", "ofc:publish", null, Duration.ofHours(1));
    SafeFetcher fetcher =
        new SafeFetcher(new FetchPolicy(Set.of("127.0.0.1"), 65536, Duration.ofSeconds(2)));
    cache =
        new JwksCache(
            () -> fetcher.fetch(jwks, true),
            FetchPolicy.describe(jwks),
            "gateway",
            Clock.systemUTC(),
            JwksCache.Settings.withMaxAge(settings.jwksMaxAge()));
    Authenticator auth =
        Authenticator.gateway(new TokenVerifier(settings, cache::find), Clock.systemUTC());
    issuerJwks.put(ISSUER, TestReports.jwksOf(key));
    ReportRecords records = new ReportRecords(pool);
    ArtifactRoutes artifacts = new ArtifactRoutes(store, PublicUrls.relative(), records);
    IssuerKeys keys =
        new IssuerKeys(this::fetchIssuer, Clock.systemUTC(), IssuerKeys.Settings.DEFAULTS);
    ReportRoutes reports =
        new ReportRoutes(
            new ReportIngest(store, records, keys, Clock.systemUTC()),
            artifacts,
            PublicUrls.relative(),
            auth);
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, PublicUrls.relative(), auth, UploadSettings.defaults());
    PublicationRoutes publications =
        new PublicationRoutes(
            new DocumentPublication(store), store, artifacts, PublicUrls.relative(), auth);
    SearchRoutes search =
        new SearchRoutes(new ReportSearch(pool), new ProfileSearch(pool), PublicUrls.relative());
    app =
        CatalogueServer.create(
                "127.0.0.1",
                0,
                TestHealth.alwaysReady(),
                OpenApiDocument.load(),
                routes -> {
                  artifacts.register(routes);
                  uploads.register(routes);
                  reports.register(routes);
                  publications.register(routes);
                  search.register(routes);
                })
            .start();
  }

  private byte[] fetchIssuer(String issuer) throws FetchException {
    byte[] answer = issuerJwks.get(issuer);
    if (answer == null) {
      throw new FetchException("status 404");
    }
    return answer;
  }

  int port() {
    return app.port();
  }

  /** A gateway token of a publisher. */
  String token(String sub) {
    Map<String, Object> claims = TestGateway.claims(ISS, AUD, sub);
    claims.put("roles", List.of("ofc:publish"));
    return gateway.es256(claims);
  }

  HttpResponse<byte[]> send(String method, String path, byte[] body, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(20))
            .method(
                method,
                body.length == 0 && !"POST".equals(method)
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    if (headers.length > 0) {
      builder.headers(headers);
    }
    return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  HttpResponse<byte[]> get(String path, String... headers)
      throws IOException, InterruptedException {
    return send("GET", path, new byte[0], headers);
  }

  HttpResponse<byte[]> upload(String sub, String query, byte[] body)
      throws IOException, InterruptedException {
    return send(
        "POST",
        "/v1/artifacts?" + query,
        body,
        "Authorization",
        "Bearer " + token(sub),
        "Content-Type",
        "application/json");
  }

  HttpResponse<byte[]> publishDefinition(String sub, String document)
      throws IOException, InterruptedException {
    return send(
        "POST",
        "/v1/definitions",
        document.getBytes(StandardCharsets.UTF_8),
        "Authorization",
        "Bearer " + token(sub),
        "Content-Type",
        "application/json");
  }

  HttpResponse<byte[]> ingest(String sub, byte[] jws) throws IOException, InterruptedException {
    return send(
        "POST",
        "/v1/reports",
        jws,
        "Authorization",
        "Bearer " + token(sub),
        "Content-Type",
        ReportIngest.MEDIA_TYPE);
  }

  /** A signed report of {@link #ISSUER}. */
  byte[] report(String id) {
    return TestReports.sign(key, TestReports.payload(ISSUER, id, 1));
  }

  static String measurement(String id, String version) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\"measurement\",\"name\":\"Accuracy\",\"assessedProperty\":\"accuracy\","
        + "\"parameterSchema\":{\"type\":\"object\",\"properties\":{\"dataset\":"
        + "{\"type\":\"string\"}},\"required\":[\"dataset\"],\"additionalProperties\":false},"
        + "\"interpretation\":\"Share of correct answers.\",\"indeterminateCases\":[],"
        + "\"valueType\":\"decimal\",\"unit\":\""
        + UNIT
        + "\"}";
  }

  static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Override
  public void close() throws IOException {
    app.stop();
    cache.close();
    pool.close();
    gateway.close();
    postgres.close();
  }

  /** A blob store whose writes fail unexpectedly while {@link #explode} is set. */
  private final class Exploding implements BlobStore {
    private final BlobStore delegate;

    Exploding(BlobStore delegate) {
      this.delegate = delegate;
    }

    @Override
    public PutOutcome put(Sha256 digest, Path source, long size) {
      if (explode) {
        throw new IllegalStateException("simulated failure");
      }
      return delegate.put(digest, source, size);
    }

    @Override
    public InputStream open(Sha256 digest) {
      return delegate.open(digest);
    }

    @Override
    public boolean exists(Sha256 digest) {
      return delegate.exists(digest);
    }

    @Override
    public void delete(Sha256 digest) {
      delegate.delete(digest);
    }

    @Override
    public void checkAccess() {
      delegate.checkAccess();
    }

    @Override
    public String kind() {
      return delegate.kind();
    }
  }
}
