package org.openfitnessframework.off.catalogue.server.cli;

import java.util.Map;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.catalogue.CatalogueInfo;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** {@code ofc version}: prints the version, the commit and the specification version. */
@Command(
    name = "version",
    mixinStandardHelpOptions = true,
    description = "Print the version of this build.")
final class VersionCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  private final Map<String, String> environment;

  VersionCommand() {
    this(System.getenv());
  }

  VersionCommand(Map<String, String> environment) {
    this.environment = environment;
  }

  @Override
  public Integer call() {
    spec.commandLine().getOut().println(describe(environment));
    spec.commandLine().getOut().flush();
    return 0;
  }

  /** Builds the version line from the image's build arguments, falling back to the JAR. */
  static String describe(Map<String, String> environment) {
    String version = environment.get("OFC_VERSION");
    if (version == null || version.isBlank()) {
      String fromJar = VersionCommand.class.getPackage().getImplementationVersion();
      version = fromJar == null ? "dev" : fromJar;
    }
    String commit = environment.getOrDefault("OFC_GIT_COMMIT", "");
    return "ofc "
        + version
        + (commit.isBlank() ? "" : " (commit " + commit + ")")
        + ", OFF specification "
        + CatalogueInfo.SPEC_VERSION;
  }
}
