package org.openfitnessframework.off.catalogue.db;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Connection settings for PostgreSQL.
 *
 * @param url JDBC URL without credentials, e.g. {@code jdbc:postgresql://db:5432/ofc}
 * @param user database user, or {@code null} to let the driver decide
 * @param password database password, or {@code null} if none is needed; never logged
 */
public record DatabaseSettings(String url, @Nullable String user, @Nullable String password) {

  /** Validates the settings. */
  public DatabaseSettings {
    Objects.requireNonNull(url, "url");
    if (!url.startsWith("jdbc:postgresql:")) {
      throw new IllegalArgumentException("database URL must start with jdbc:postgresql:");
    }
  }

  /** Never prints the password. */
  @Override
  public String toString() {
    return "DatabaseSettings[url=" + url + ", user=" + user + "]";
  }
}
