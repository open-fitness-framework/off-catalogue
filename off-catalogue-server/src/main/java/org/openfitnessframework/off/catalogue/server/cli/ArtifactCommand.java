package org.openfitnessframework.off.catalogue.server.cli;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Database;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Tombstone;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofc artifact}: operator commands on stored artifacts (PROJ-12). */
@Command(
    name = "artifact",
    mixinStandardHelpOptions = true,
    description = "Operator commands on stored artifacts: legal deletion and lifting it.",
    subcommands = {ArtifactCommand.Delete.class, ArtifactCommand.LiftDeletion.class})
final class ArtifactCommand implements Runnable {

  @Spec CommandSpec spec = CommandSpec.create();

  @Override
  public void run() {
    throw new CommandLine.ParameterException(
        spec.commandLine(), "Missing command: delete or lift-deletion.");
  }

  private static String categories() {
    return Arrays.stream(DeletionReason.values())
        .map(DeletionReason::category)
        .collect(Collectors.joining(", "));
  }

  /** {@code ofc artifact delete --digest <hex> --reason <category>}. */
  @Command(
      name = "delete",
      mixinStandardHelpOptions = true,
      description =
          "Delete an artifact for a legal reason. Keeps only a tombstone (digest, artifact type,"
              + " time, reason category); removes the bytes, also every object version in S3."
              + " Running it again completes a deletion left incomplete. Needs a blob store"
              + " credential that may delete object versions and bypass governance retention.")
  static final class Delete implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin DatabaseOptions database = new DatabaseOptions();

    @Mixin BlobStoreOptions blobStore = new BlobStoreOptions();

    @Option(names = "--digest", paramLabel = "<hex>", description = "The sha-256 digest (hex).")
    @Nullable String digest;

    @Option(
        names = "--reason",
        paramLabel = "<category>",
        description =
            "The reason category: personal-data, copyright, illegal-content, court-order or"
                + " other.")
    @Nullable String reason;

    @Override
    public Integer call() {
      String given = reason;
      if (given == null || given.isEmpty()) {
        return Operator.fail(spec, "--reason is required: one of " + categories() + ".");
      }
      Optional<DeletionReason> category = DeletionReason.fromCategory(given);
      if (category.isEmpty()) {
        return Operator.fail(
            spec, "Unknown reason category '" + given + "': use one of " + categories() + ".");
      }
      Optional<Sha256> parsed = digest == null ? Optional.empty() : Sha256.parse(digest);
      if (parsed.isEmpty()) {
        return Operator.fail(spec, "--digest must be 64 lowercase hexadecimal characters.");
      }
      BlobStore blobs = blobStore.create(spec);
      try (HikariDataSource pool = Database.pool(database.settings(spec))) {
        LegalDeletion.Outcome outcome =
            new LegalDeletion(pool, Clock.systemUTC()).delete(parsed.get(), category.get(), blobs);
        Tombstone tombstone = outcome.tombstone();
        if (outcome.alreadyDeleted()) {
          Operator.print(
              spec,
              "Already deleted; completed what was left. The first deletion time and reason"
                  + " category stay.");
        }
        print(spec, tombstone);
        return 0;
      } catch (LegalDeletion.RefusedException e) {
        return Operator.fail(spec, e.getMessage());
      } catch (LegalDeletion.BytesNotRemovedException e) {
        print(spec, e.tombstone());
        spec.commandLine()
            .getErr()
            .println(
                "ofc: The tombstone of "
                    + parsed.get()
                    + " is in place, but its bytes could not be removed from the blob store ("
                    + e.getMessage()
                    + "). Run the command again to complete the deletion.");
        spec.commandLine().getErr().flush();
        return Ofc.EXIT_INTERNAL_ERROR;
      } finally {
        if (blobs instanceof AutoCloseable closeable) {
          try {
            closeable.close();
          } catch (Exception e) {
            // Nothing to do: the process ends
          }
        }
      }
    }

    private static void print(CommandSpec spec, Tombstone tombstone) {
      Operator.print(spec, "Digest: " + tombstone.digest());
      Operator.print(spec, "Artifact type: " + tombstone.type().specName());
      Operator.print(
          spec, "Deleted at: " + DateTimeFormatter.ISO_INSTANT.format(tombstone.deletedAt()));
      Operator.print(spec, "Reason: " + tombstone.reason().category());
    }
  }

  /** {@code ofc artifact lift-deletion --digest <hex>}. */
  @Command(
      name = "lift-deletion",
      mixinStandardHelpOptions = true,
      description =
          "Lift a legal deletion: remove the tombstone. The bytes can then be published again"
              + " through the normal endpoints.")
  static final class LiftDeletion implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin DatabaseOptions database = new DatabaseOptions();

    @Option(names = "--digest", paramLabel = "<hex>", description = "The sha-256 digest (hex).")
    @Nullable String digest;

    @Override
    public Integer call() {
      Optional<Sha256> parsed = digest == null ? Optional.empty() : Sha256.parse(digest);
      if (parsed.isEmpty()) {
        return Operator.fail(spec, "--digest must be 64 lowercase hexadecimal characters.");
      }
      try (HikariDataSource pool = Database.pool(database.settings(spec))) {
        Tombstone lifted = new LegalDeletion(pool, Clock.systemUTC()).lift(parsed.get());
        Operator.print(spec, "Deletion lifted: " + lifted.digest());
        return 0;
      } catch (LegalDeletion.RefusedException e) {
        return Operator.fail(spec, e.getMessage());
      }
    }
  }
}
