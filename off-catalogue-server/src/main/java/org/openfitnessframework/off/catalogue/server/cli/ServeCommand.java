package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import java.io.IOException;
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
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.search.DefinitionSearch;
import org.openfitnessframework.off.catalogue.search.ProfileSearch;
import org.openfitnessframework.off.catalogue.search.ReportSearch;
import org.openfitnessframework.off.catalogue.server.ArtifactRoutes;
import org.openfitnessframework.off.catalogue.server.BuildInfo;
import org.openfitnessframework.off.catalogue.server.CatalogueServer;
import org.openfitnessframework.off.catalogue.server.DefinitionRoutes;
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
import org.openfitnessframework.off.catalogue.server.WithdrawalRoutes;
import org.openfitnessframework.off.catalogue.server.dcat.DcatView;
import org.openfitnessframework.off.catalogue.server.logging.LogSettings;
import org.openfitnessframework.off.catalogue.server.metrics.MetricsServer;
import org.openfitnessframework.off.catalogue.server.metrics.ProcessMetrics;
import org.openfitnessframework.off.catalogue.server.pages.OperatorSettings;
import org.openfitnessframework.off.catalogue.server.pages.PageRoutes;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.MeteredBlobStore;
import org.openfitnessframework.off.catalogue.store.Withdrawals;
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
      names = "--operator-name",
      paramLabel = "<name>",
      defaultValue = "${env:OFC_OPERATOR_NAME}",
      description =
          "Operator of the deployment, shown in the page footer and the DCAT catalog; at most 200"
              + " characters (env OFC_OPERATOR_NAME).")
  @Nullable String operatorName;

  @Option(
      names = "--operator-url",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_OPERATOR_URL}",
      description = "Web site of the operator, an absolute http(s) URL (env OFC_OPERATOR_URL).")
  @Nullable String operatorUrl;

  @Option(
      names = "--contact-email",
      paramLabel = "<address>",
      defaultValue = "${env:OFC_CONTACT_EMAIL}",
      description = "Contact e-mail address of the operator (env OFC_CONTACT_EMAIL).")
  @Nullable String contactEmail;

  @Option(
      names = "--legal-notice-url",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_LEGAL_NOTICE_URL}",
      description =
          "Legal notice of the operator, an absolute http(s) URL (env OFC_LEGAL_NOTICE_URL).")
  @Nullable String legalNoticeUrl;

  @Option(
      names = "--privacy-url",
      paramLabel = "<url>",
      defaultValue = "${env:OFC_PRIVACY_URL}",
      description =
          "Privacy statement of the operator, an absolute http(s) URL (env OFC_PRIVACY_URL).")
  @Nullable String privacyUrl;

  @Option(
      names = "--health-token-file",
      paramLabel = "<file>",
      defaultValue = "${env:HEALTH_TOKEN_FILE}",
      description =
          "File with the token for /health; /health answers 401 without it"
              + " (env HEALTH_TOKEN_FILE; HEALTH_TOKEN is refused).")
  @Nullable Path healthTokenFile;

  @Option(
      names = "--metrics-enabled",
      paramLabel = "<true|false>",
      defaultValue = "${env:OFC_METRICS_ENABLED:-false}",
      description =
          "Serve /metrics on the management port; any value other than true is off"
              + " (env OFC_METRICS_ENABLED, default false).")
  String metricsEnabled = "false";

  @Option(
      names = "--metrics-port",
      paramLabel = "<port>",
      defaultValue = "${env:OFC_METRICS_PORT:-9464}",
      description =
          "Management port for /metrics, never routed through the gateway"
              + " (env OFC_METRICS_PORT, default 9464).")
  String metricsPort = "9464";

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

  /**
   * A started server with its pool, blob store, gateway, checks and management port; closing stops
   * all of them.
   */
  record Running(
      Javalin app,
      HikariDataSource pool,
      BlobStore blobStore,
      GatewayOptions.Gateway gateway,
      HealthChecks health,
      @Nullable MetricsServer metrics)
      implements AutoCloseable {
    @Override
    public void close() {
      app.stop();
      if (metrics != null) {
        metrics.close();
      }
      ProcessMetrics.release(pool);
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
          LOG.atWarn()
              .setMessage("blob_store.close_failed")
              .addKeyValue("error", e.getClass().getName())
              .log();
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
    try {
      LogSettings.apply(LogSettings.parse(environment.get(LogSettings.ENV)));
    } catch (IllegalArgumentException e) {
      throw new picocli.CommandLine.ParameterException(spec.commandLine(), e.getMessage());
    }
    Integer managementPort = managementPort();
    PublicUrls urls;
    try {
      urls = PublicUrls.of(publicBaseUrl);
    } catch (IllegalArgumentException e) {
      throw new picocli.CommandLine.ParameterException(spec.commandLine(), e.getMessage());
    }
    OperatorSettings operator;
    try {
      operator =
          OperatorSettings.of(operatorName, operatorUrl, contactEmail, legalNoticeUrl, privacyUrl);
    } catch (IllegalArgumentException e) {
      throw new picocli.CommandLine.ParameterException(spec.commandLine(), e.getMessage());
    }
    var databaseSettings = database.settings(spec);
    UploadSettings uploadSettings = upload.settings(spec);
    GatewayOptions.Gateway gatewaySetup = gateway.create(spec, Clock.systemUTC());
    // AC-15: bound before anything else is created, so a port in use stops the start at once
    MetricsServer metrics = managementPort == null ? null : bindMetrics(managementPort);
    BlobStore blobs;
    HikariDataSource pool;
    try {
      blobs = new MeteredBlobStore(blobStore.create(spec));
      pool = Database.pool(databaseSettings);
    } catch (RuntimeException e) {
      if (metrics != null) {
        metrics.close();
      }
      throw e;
    }
    HealthChecks health = new HealthChecks(healthChecks(pool, blobs, gatewaySetup));
    BuildInfo build = BuildInfo.fromEnvironment(environment);
    HealthRoutes healthRoutes =
        new HealthRoutes(
            health, HealthToken.load(healthTokenFile, environment.get("HEALTH_TOKEN")), build);
    if (metrics != null) {
      ProcessMetrics.register(pool, build);
    }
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
    DefinitionRoutes definitions = new DefinitionRoutes(new DefinitionSearch(pool), urls);
    PageRoutes pages =
        new PageRoutes(store, reportRecords, search, definitions, issuers, urls, operator);
    DcatView dcat = new DcatView(urls.base(), operator);
    PublisherRoutes publisher = new PublisherRoutes(gatewaySetup.authenticator());
    UploadRoutes uploads =
        new UploadRoutes(store, artifacts, urls, gatewaySetup.authenticator(), uploadSettings);
    PublicationRoutes publications =
        new PublicationRoutes(
            new DocumentPublication(store), store, artifacts, urls, gatewaySetup.authenticator());
    WithdrawalRoutes withdrawals =
        new WithdrawalRoutes(
            new Withdrawals(pool, Clock.systemUTC()), artifacts, gatewaySetup.authenticator());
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
              definitions.register(routes);
              withdrawals.register(routes);
              pages.register(routes);
              dcat.register(routes);
            });
    Running running = new Running(app, pool, blobs, gatewaySetup, health, metrics);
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
    var started =
        LOG.atInfo()
            .setMessage("server.started")
            .addKeyValue("port", app.port())
            .addKeyValue("blobStore", blobs.kind());
    if (metrics != null) {
      started = started.addKeyValue("metricsPort", metrics.port());
    }
    started.log();
    return running;
  }

  /**
   * The management port if metrics are on ({@code OFC_METRICS_ENABLED=true}), otherwise null: then
   * no port is touched (AC-11, AC-15).
   */
  private @Nullable Integer managementPort() {
    if (!"true".equalsIgnoreCase(metricsEnabled.strip())) {
      return null;
    }
    int value;
    try {
      value = Integer.parseInt(metricsPort.strip());
    } catch (NumberFormatException e) {
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(), "Invalid OFC_METRICS_PORT: use a port from 1 to 65535.");
    }
    if (value < 1 || value > 65535) {
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(), "Invalid OFC_METRICS_PORT: use a port from 1 to 65535.");
    }
    if (value == port) {
      // EC-6
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(),
          "OFC_METRICS_PORT " + value + " equals PORT: the management port needs its own port.");
    }
    return value;
  }

  private MetricsServer bindMetrics(int managementPort) {
    try {
      return MetricsServer.start(host, managementPort, CatalogueMetrics.REGISTRY);
    } catch (IOException | RuntimeException e) {
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(),
          "Cannot open the management port "
              + managementPort
              + " (OFC_METRICS_PORT): "
              + e.getClass().getSimpleName()
              + ", the port is probably in use.");
    }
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
                  LOG.atInfo().setMessage("server.stopping").log();
                  running.close();
                  stopped.countDown();
                },
                "ofc-shutdown"));
    stopped.await();
    return 0;
  }
}
