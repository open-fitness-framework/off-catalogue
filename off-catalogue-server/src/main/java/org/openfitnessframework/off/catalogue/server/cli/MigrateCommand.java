package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.db.Migrations;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** {@code ofc migrate}: applies the pending database migrations and exits. */
@Command(
    name = "migrate",
    mixinStandardHelpOptions = true,
    description = "Apply the pending database migrations and exit.")
final class MigrateCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin DatabaseOptions database = new DatabaseOptions();

  @Override
  public Integer call() {
    try (HikariDataSource pool = Database.pool(database.settings(spec))) {
      int applied = Migrations.migrate(pool);
      spec.commandLine().getOut().println("Migrations applied: " + applied);
      spec.commandLine().getOut().flush();
    }
    return 0;
  }
}
