package org.openfitnessframework.off.catalogue.server.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.DatabaseSettings;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;

/** Database options shared by the commands; each also has an {@code OFC_…} variable. */
final class DatabaseOptions {

  @Option(
      names = "--database-url",
      paramLabel = "<jdbc-url>",
      defaultValue = "${env:OFC_DATABASE_URL}",
      description = "JDBC URL without credentials (env OFC_DATABASE_URL).")
  @Nullable String url;

  @Option(
      names = "--database-user",
      paramLabel = "<user>",
      defaultValue = "${env:OFC_DATABASE_USER}",
      description = "Database user (env OFC_DATABASE_USER).")
  @Nullable String user;

  @Option(
      names = "--database-password-file",
      paramLabel = "<file>",
      defaultValue = "${env:OFC_DATABASE_PASSWORD_FILE}",
      description = "File with the database password (env OFC_DATABASE_PASSWORD_FILE).")
  @Nullable Path passwordFile;

  /**
   * Builds the settings from the options.
   *
   * @param spec the command, for usage errors
   * @return the settings
   * @throws ParameterException (exit code 2) if the URL is missing or invalid or the password file
   *     cannot be read
   */
  DatabaseSettings settings(CommandSpec spec) {
    String jdbcUrl = url;
    if (jdbcUrl == null || jdbcUrl.isBlank()) {
      throw new ParameterException(
          spec.commandLine(), "Missing database URL: set OFC_DATABASE_URL or --database-url.");
    }
    String password = null;
    if (passwordFile != null) {
      try {
        password = stripLineEnd(Files.readString(passwordFile, StandardCharsets.UTF_8));
      } catch (IOException e) {
        // The path only, never the content
        throw new ParameterException(
            spec.commandLine(), "Cannot read the database password file " + passwordFile + ".");
      }
    }
    try {
      return new DatabaseSettings(jdbcUrl, user, password);
    } catch (IllegalArgumentException e) {
      throw new ParameterException(spec.commandLine(), "Invalid database URL: " + e.getMessage());
    }
  }

  /** Removes one trailing line break, as editors and secret mounts often add one. */
  static String stripLineEnd(String value) {
    if (value.endsWith("\r\n")) {
      return value.substring(0, value.length() - 2);
    }
    if (value.endsWith("\n")) {
      return value.substring(0, value.length() - 1);
    }
    return value;
  }
}
