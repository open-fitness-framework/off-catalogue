package org.openfitnessframework.off.catalogue.db;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.openfitnessframework.off.catalogue.index.IndexBackfill;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies the SQL migrations in {@code db/migration} with Flyway and fills the search indexes of
 * earlier documents. Run by {@code ofc migrate} only, never when the catalogue starts serving.
 */
public final class Migrations {

  /**
   * Version of the newest migration in this build. Update it with every new migration; a unit test
   * compares it with the files in {@code db/migration}.
   */
  public static final String LATEST_VERSION = "7";

  /** Flyway's history table, in the schema of the connection. */
  public static final String HISTORY_TABLE = "flyway_schema_history";

  /** Classpath location of the migrations. */
  public static final String LOCATION = "classpath:db/migration";

  private static final Logger LOG = LoggerFactory.getLogger(Migrations.class);

  private Migrations() {}

  /**
   * Applies all pending migrations, then indexes the reports and profiles stored before the search
   * indexes existed (PROJ-8, {@link IndexBackfill}). Idempotent: migrations already applied are
   * skipped, and only documents without index rows are indexed.
   *
   * @param dataSource the database to migrate
   * @return the number of migrations applied by this call
   */
  public static int migrate(DataSource dataSource) {
    MigrateResult result =
        Flyway.configure()
            .dataSource(dataSource)
            .locations(LOCATION)
            .failOnMissingLocations(true)
            .load()
            .migrate();
    IndexBackfill.Result indexed = IndexBackfill.run(dataSource);
    if (indexed.reports() > 0 || indexed.profiles() > 0) {
      LOG.atInfo()
          .setMessage("index.backfilled")
          .addKeyValue("reports", indexed.reports())
          .addKeyValue("profiles", indexed.profiles())
          .log();
    }
    return result.migrationsExecuted;
  }
}
