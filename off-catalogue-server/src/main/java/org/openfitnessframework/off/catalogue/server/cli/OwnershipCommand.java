package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.ownership.OwnershipAdmin;
import org.openfitnessframework.off.catalogue.ownership.OwnershipException;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofc ownership}: operator commands on id ownership. */
@Command(
    name = "ownership",
    mixinStandardHelpOptions = true,
    description = "Operator commands on id ownership.",
    subcommands = {OwnershipCommand.Reassign.class})
final class OwnershipCommand implements Runnable {

  @Spec CommandSpec spec = CommandSpec.create();

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command: reassign.");
  }

  /** {@code ofc ownership reassign --to <sub> (--id <id> | --from <sub>)}. */
  @Command(
      name = "reassign",
      mixinStandardHelpOptions = true,
      description =
          "Make <sub> the owner of one id (--id) or of every id owned by another sub (--from)."
              + " Prints the number of ids changed. One transaction.")
  static final class Reassign implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin DatabaseOptions database = new DatabaseOptions();

    @Option(names = "--to", paramLabel = "<sub>", required = true, description = "The new owner.")
    String to = "";

    @Option(names = "--id", paramLabel = "<id>", description = "The id to reassign.")
    @Nullable String id;

    @Option(
        names = "--from",
        paramLabel = "<sub>",
        description = "Reassign every id owned by this sub.")
    @Nullable String from;

    @Override
    public Integer call() {
      String one = id;
      String previous = from;
      if ((one == null) == (previous == null)) {
        return Operator.fail(spec, "Give exactly one of --id and --from.");
      }
      if (to.isEmpty() || to.startsWith("erased:")) {
        return Operator.fail(
            spec, "--to must be a non-empty sub that does not start with erased:.");
      }
      try (HikariDataSource pool = Database.pool(database.settings(spec))) {
        OwnershipAdmin admin = new OwnershipAdmin(pool, UUID::randomUUID);
        int changed = one != null ? admin.reassignId(one, to) : admin.reassignOwner(previous, to);
        if (changed == 0) {
          Operator.print(spec, "Nothing changed: no id to reassign. Ids changed: 0");
        } else {
          Operator.print(spec, "Ids changed: " + changed);
        }
        return 0;
      } catch (OwnershipException e) {
        return Operator.fail(spec, e.getMessage());
      }
    }
  }
}
