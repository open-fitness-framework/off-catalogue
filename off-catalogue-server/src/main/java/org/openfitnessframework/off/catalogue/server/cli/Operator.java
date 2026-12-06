package org.openfitnessframework.off.catalogue.server.cli;

import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Model.CommandSpec;

/** Output helpers of the operator commands. */
final class Operator {

  private Operator() {}

  static void print(CommandSpec spec, String line) {
    spec.commandLine().getOut().println(line);
    spec.commandLine().getOut().flush();
  }

  /** Writes the reason to stderr and returns the usage exit code; nothing was changed. */
  static int fail(CommandSpec spec, @Nullable String reason) {
    spec.commandLine().getErr().println("ofc: " + reason + " Nothing was changed.");
    spec.commandLine().getErr().flush();
    return Ofc.EXIT_USAGE;
  }
}
