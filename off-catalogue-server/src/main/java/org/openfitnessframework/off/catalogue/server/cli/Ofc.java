package org.openfitnessframework.off.catalogue.server.cli;

import java.io.PrintWriter;
import org.openfitnessframework.off.catalogue.server.logging.LogSettings;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * The {@code ofc} command. Exit codes: {@code 0} success, {@code 2} usage error or invalid input,
 * {@code 3} internal error.
 */
@Command(
    name = "ofc",
    mixinStandardHelpOptions = true,
    description = "OFF Catalogue: repository and discovery service of the Open Fitness Framework.",
    versionProvider = Ofc.Version.class,
    subcommands = {
      ServeCommand.class,
      MigrateCommand.class,
      OwnershipCommand.class,
      PublisherCommand.class,
      ArtifactCommand.class,
      VersionCommand.class
    })
public final class Ofc implements Runnable {

  /** Exit code for an internal error. */
  public static final int EXIT_INTERNAL_ERROR = 3;

  /** Exit code for a usage error or invalid input. */
  public static final int EXIT_USAGE = 2;

  @Spec CommandSpec spec = CommandSpec.create();

  /** Answers {@code ofc --version} with the same line as {@code ofc version}. */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {VersionCommand.describe(System.getenv())};
    }
  }

  /** Without a subcommand: print the usage and fail. */
  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }

  /**
   * Builds the command line with the exit codes of the design system.
   *
   * @param out standard output
   * @param err diagnostics
   * @return the configured command line
   */
  public static CommandLine commandLine(PrintWriter out, PrintWriter err) {
    CommandLine commandLine = new CommandLine(new Ofc());
    commandLine.setOut(out);
    commandLine.setErr(err);
    commandLine.setExecutionExceptionHandler((e, cl, parseResult) -> {
      // Class and message only: messages from our code never contain credentials
      cl.getErr().println("ofc: " + e.getClass().getSimpleName() + ": " + e.getMessage());
      cl.getErr().flush();
      return EXIT_INTERNAL_ERROR;
    });
    return commandLine;
  }

  /**
   * Entry point.
   *
   * @param args command line arguments
   */
  public static void main(String[] args) {
    // Before the first log line: stdout for serve, stderr for every other command (AC-2)
    LogSettings.chooseTarget(args);
    try {
      LogSettings.apply(LogSettings.parse(System.getenv(LogSettings.ENV)));
    } catch (IllegalArgumentException e) {
      System.err.println("ofc: " + e.getMessage());
      System.exit(EXIT_USAGE);
    }
    PrintWriter out = new PrintWriter(System.out, true, java.nio.charset.StandardCharsets.UTF_8);
    PrintWriter err = new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8);
    System.exit(commandLine(out, err).execute(args));
  }
}
