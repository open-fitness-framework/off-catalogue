package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.DatabaseReadiness;
import org.openfitnessframework.off.catalogue.server.CatalogueServer;
import org.openfitnessframework.off.catalogue.server.OpenApiDocument;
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

  /** A started server with its pool; closing stops both. */
  record Running(Javalin app, HikariDataSource pool) implements AutoCloseable {
    @Override
    public void close() {
      app.stop();
      pool.close();
    }
  }

  /** Starts the server and returns once it listens. */
  Running start() {
    if (port < 0 || port > 65535) {
      throw new picocli.CommandLine.ParameterException(
          spec.commandLine(), "Invalid port " + port + ".");
    }
    HikariDataSource pool = Database.pool(database.settings(spec));
    DatabaseReadiness readiness = new DatabaseReadiness(pool, Database.CONNECTION_TIMEOUT);
    Javalin app = CatalogueServer.create(host, port, readiness::isReady, OpenApiDocument.load());
    try {
      app.start();
    } catch (RuntimeException e) {
      pool.close();
      throw e;
    }
    LOG.info("server.started port={}", app.port());
    return new Running(app, pool);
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
