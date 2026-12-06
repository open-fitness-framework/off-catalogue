package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.fetch.IssuerJwksFetcher;
import org.openfitnessframework.off.catalogue.health.DatabaseHealth;
import org.openfitnessframework.off.catalogue.health.GatewayJwksHealth;
import org.openfitnessframework.off.catalogue.health.HealthCheck;
import org.openfitnessframework.off.catalogue.health.HealthChecks;
import org.openfitnessframework.off.catalogue.health.StorageHealth;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.server.ArtifactRoutes;
import org.openfitnessframework.off.catalogue.server.BuildInfo;
import org.openfitnessframework.off.catalogue.server.CatalogueServer;
import org.openfitnessframework.off.catalogue.server.HealthRoutes;
import org.openfitnessframework.off.catalogue.server.HealthToken;
import org.openfitnessframework.off.catalogue.server.IssuerRoutes;
import org.openfitnessframework.off.catalogue.server.OpenApiDocument;
import org.openfitnessframework.off.catalogue.server.PublicUrls;
import org.openfitnessframework.off.catalogue.server.PublicationRoutes;
import org.openfitnessframework.off.catalogue.server.PublisherRoutes;
import org.openfitnessframework.off.catalogue.server.ReportRoutes;
import org.openfitnessframework.off.catalogue.server.SearchRoutes;
import org.openfitnessframework.off.catalogue.server.UploadRoutes;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofc serve}: starts the HTTP server and runs until the process is stopped. Never runs
 * migrations.
 */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = "Start the HTTP server; runs until stopped. Does not migrate the database.")
final class ServeCommand implements Callable<Integer> {

  private static final Logger LOG = LoggerFactory.getLogger(ServeCommand.class);

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin DatabaseOptions database = new DatabaseOptions();

  @Mixin BlobStoreOptions blobStore = new BlobStoreOptions();

  @Mixin GatewayOptions gateway = new GatewayOptions();

  @Mixin UploadOptions upload = new UploadOptions();

  @Option(
      names = "--public-base-url",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_PUBLIC_BASE_URL}",
      description =
          "Public base URL for the links the API hands out; root-relative links without it"
              + " (env OFC_PUBLIC_BASE_URL).")
  @Nullable String publicBaseUrl;

  @Option(
      names = "--health-token-file",
      paramLabel = "<file>",
      defaultValue = "${env:HEALTH_TOKEN_FILE}",
      description =
          "File with the token for /health; /health answers 401 without it"
              + " (env HEALTH_TOKEN_FILE; HEALTH_TOKEN is refused).")
  @Nullable Path healthTokenFile;

  /** The process environment; replaced in tests. */
  Map<String, String> environment = System.getenv();

  @Option(
      names = "--port",
      paramLabel = "<port>",
      defaultValue = "${env:PORT:-8080}",
      description = "HTTP port on all interfaces (env PORT, default 8080).")
  int port = 8080;

  @Option(
      names = "--host",
      paramLabel = "<host>",
      defaultValue = "${env:OFC_HOST:-0.0.0.0}",
      description = "Interface to bind (env OFC_HOST, default 0.0.0.0).")
  String host = "0.0.0.0";

  /** A started server with its pool, blob store, gateway and checks; closing stops all of them. */
  record Running(
      Javalin app,
      HikariDataSource pool,
      BlobStore blobStore,
      GatewayOptions.Gateway gateway,
      HealthChecks health)
      implements AutoCloseable {
    @Override
    public void close() {
      app.stop();
      health.close();
      JwksCache cache = gateway.cache();
      if (cache != null) {
        cache.close();
      }
      pool.close();
      if (blobStore instanceof AutoCloseable closeable) {
        try {
          closeable.close();
        } catch (Exception e) {
          LOG.warn("blob_store.close_failed exception={}", e.getClass().getName());
        }
      }
    }
  }

  /** Starts the server and returns once it listens. */
  Running start() {
    if (port < 0 || port > 65535) {
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(), "Invalid port " + port + ".");
    }
    PublicUrls urls;
    try {
      urls = PublicUrls.of(publicBaseUrl);
    } catch (IllegalArgumentException e) {
      throw new picocli.CommandLine.ParameterException(spec.commandLine(), e.getMessage());
    }
    var databaseSettings = database.settings(spec);
    UploadSettings uploadSettings = upload.settings(spec);
    GatewayOptions.Gateway gatewaySetup = gateway.create(spec, Clock.systemUTC());
    BlobStore blobs = blobStore.create(spec);
    HikariDataSource pool = Database.pool(databaseSettings);
    HealthChecks health = new HealthChecks(healthChecks(pool, blobs, gatewaySetup));
    HealthRoutes healthRoutes =
        new HealthRoutes(
            health,
            HealthToken.load(healthTokenFile, environment.get("HEALTH_TOKEN")),
            BuildInfo.fromEnvironment(environment));
    ArtifactStore store =
        new ArtifactStore(
            pool, blobs, Clock.systemUTC(), Path.of(System.getProperty("java.io.tmpdir")));
    ReportRecords reportRecords = new ReportRecords(pool);
    ArtifactRoutes artifacts = new ArtifactRoutes(store, urls, reportRecords);
    IssuerJwksFetcher issuerFetcher = new IssuerJwksFetcher(gatewaySetup.fetcher());
    IssuerKeys issuerKeys =
        new IssuerKeys(issuerFetcher::fetch, Clock.systemUTC(), IssuerKeys.Settings.DEFAULTS);
    ReportRoutes reports =
        new ReportRoutes(
            new ReportIngest(store, reportRecords, issuerKeys, Clock.systemUTC()),
            artifacts,
            urls,
            gatewaySetup.authenticator());
    IssuerRoutes issuers = new IssuerRoutes(new IssuerDirectory(pool), urls);
    SearchRoutes search = new SearchRoutes(new ReportSearch(pool), new ProfileSearch(pool), urls);
    PublisherRoutes publisher = new PublisherRoutes(gatewaySetup.authenticator());
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, urls, gatewaySetup.authenticator(), uploadSettings);
    PublicationRoutes publications =
        new PublicationRoutes(
            new DocumentPublication(store), store, artifacts, urls, gatewaySetup.authenticator());
    Javalin app =
        CatalogueServer.create(
            host,
            port,
            healthRoutes,
            OpenApiDocument.load(),
            routes -> {
              artifacts.register(routes);
              publisher.register(routes);
              uploads.register(routes);
              reports.register(routes);
              issuers.register(routes);
              publications.register(routes);
              search.register(routes);
            });
    Running running = new Running(app, pool, blobs, gatewaySetup, health);
    try {
      app.start();
    } catch (RuntimeException e) {
      running.close();
      throw e;
    }
    JwksCache cache = gatewaySetup.cache();
    if (cache != null) {
      // In the background: the start never waits for the gateway
      cache.start();
    }
    LOG.info("server.started port={} blobStore={}", app.port(), blobs.kind());
    return running;
  }

  /** The configured components: {@code gateway-jwks} only with a gateway. */
  private static List<HealthCheck> healthChecks(
      HikariDataSource pool, BlobStore blobs, GatewayOptions.Gateway gateway) {
    List<HealthCheck> checks = new ArrayList<>();
    checks.add(new DatabaseHealth(pool));
    checks.add(new StorageHealth(blobs));
    JwksCache cache = gateway.cache();
    if (cache != null) {
      checks.add(new GatewayJwksHealth(cache));
    }
    return checks;
  }

  @Override
  public Integer call() throws InterruptedException {
    Running running = start();
    CountDownLatch stopped = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  LOG.info("server.stopping");
                  running.close();
                  stopped.countDown();
                },
                "ofc-shutdown"));
    stopped.await();
    return 0;
  }
}
