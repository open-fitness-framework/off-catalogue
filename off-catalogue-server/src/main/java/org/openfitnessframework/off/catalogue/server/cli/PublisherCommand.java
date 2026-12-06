package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.ownership.OwnershipAdmin;
import org.openfitnessframework.off.catalogue.ownership.OwnershipException;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofc publisher}: operator commands on publisher records. */
@Command(
    name = "publisher",
    mixinStandardHelpOptions = true,
    description = "Operator commands on publisher records.",
    subcommands = {PublisherCommand.Pseudonymise.class})
final class PublisherCommand implements Runnable {

  @Spec CommandSpec spec = CommandSpec.create();

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command: pseudonymise.");
  }

  /** {@code ofc publisher pseudonymise --sub <sub>}. */
  @Command(
      name = "pseudonymise",
      mixinStandardHelpOptions = true,
      description =
          "Replace every recorded occurrence of a sub (owner of ids, provenance) by a new"
              + " pseudonym erased:<uuid> and remove its labels. One transaction.")
  static final class Pseudonymise implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin DatabaseOptions database = new DatabaseOptions();

    @Option(
        names = "--sub",
        paramLabel = "<sub>",
        required = true,
        description = "The sub to erase.")
    String sub = "";

    @Override
    public Integer call() {
      if (sub.isEmpty()) {
        return Operator.fail(spec, "--sub must not be empty.");
      }
      try (HikariDataSource pool = Database.pool(database.settings(spec))) {
        OwnershipAdmin.Pseudonymised result =
            new OwnershipAdmin(pool, UUID::randomUUID).pseudonymise(sub);
        String pseudonym = result.pseudonym();
        if (pseudonym == null) {
          Operator.print(spec, "Nothing changed: no records of this sub. Records changed: 0");
        } else {
          Operator.print(spec, "Pseudonym: " + pseudonym);
          Operator.print(
              spec,
              "Records changed: "
                  + result.records()
                  + " (ids owned: "
                  + result.ids()
                  + ", provenance: "
                  + result.provenance()
                  + ")");
        }
        return 0;
      } catch (OwnershipException e) {
        return Operator.fail(spec, e.getMessage());
      }
    }
  }
}
