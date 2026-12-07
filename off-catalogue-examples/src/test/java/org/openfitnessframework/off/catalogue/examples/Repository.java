package org.openfitnessframework.off.catalogue.examples;

import java.nio.file.Files;
import java.nio.file.Path;

/** Paths of the repository, seen from the module's working directory. */
final class Repository {

  private Repository() {}

  /** The repository root (the parent of this module). */
  static Path root() {
    Path here = Path.of("").toAbsolutePath();
    for (Path dir = here; dir != null; dir = dir.getParent()) {
      if (Files.isDirectory(dir.resolve("vendor").resolve("off-specification"))
          && Files.isRegularFile(dir.resolve("pom.xml"))) {
        return dir;
      }
    }
    throw new IllegalStateException("repository root not found from " + here);
  }

  /** {@code vendor/off-specification}. */
  static Path vendor() {
    return root().resolve("vendor").resolve("off-specification");
  }

  /** {@code vendor/off-specification/examples}. */
  static Path examples() {
    return vendor().resolve("examples");
  }
}
