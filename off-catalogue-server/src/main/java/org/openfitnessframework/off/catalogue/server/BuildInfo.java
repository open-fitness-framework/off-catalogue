package org.openfitnessframework.off.catalogue.server;

import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Version and commit of this build, from the image's {@code OFC_VERSION} and {@code
 * OFC_GIT_COMMIT}, which the {@code Dockerfile} sets from the build arguments {@code APP_VERSION}
 * and {@code GIT_COMMIT}.
 *
 * @param version the version; the JAR's version or {@code dev} outside the image
 * @param commit the commit; {@code unknown} outside the image
 */
public record BuildInfo(String version, String commit) {

  /** Commit reported when the build has none. */
  public static final String UNKNOWN_COMMIT = "unknown";

  /** Checks the values. */
  public BuildInfo {
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(commit, "commit");
  }

  /**
   * Reads the build from the process environment.
   *
   * @return the build
   */
  public static BuildInfo current() {
    return fromEnvironment(System.getenv());
  }

  /**
   * Reads the build from an environment.
   *
   * @param environment the variables
   * @return the build
   */
  public static BuildInfo fromEnvironment(Map<String, String> environment) {
    String version = blankToNull(environment.get("OFC_VERSION"));
    if (version == null) {
      String fromJar = BuildInfo.class.getPackage().getImplementationVersion();
      version = fromJar == null ? "dev" : fromJar;
    }
    String commit = blankToNull(environment.get("OFC_GIT_COMMIT"));
    return new BuildInfo(version, commit == null ? UNKNOWN_COMMIT : commit);
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
