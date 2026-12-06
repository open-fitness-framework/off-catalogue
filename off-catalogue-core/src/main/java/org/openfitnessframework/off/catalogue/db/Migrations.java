package org.openfitnessframework.off.catalogue.db;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

/**
 * Applies the SQL migrations in {@code db/migration} with Flyway. Run by {@code ofc migrate} only,
 * never when the catalogue starts serving.
 */
public final class Migrations {

  /** Classpath location of the migrations. */
  public static final String LOCATION = "classpath:db/migration";

  private Migrations() {}

  /**
   * Applies all pending migrations. Idempotent: migrations already applied are skipped.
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
    return result.migrationsExecuted;
  }
}
