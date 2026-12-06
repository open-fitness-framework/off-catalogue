package org.openfitnessframework.off.catalogue.health;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The result of one component's check.
 *
 * @param name the component's name
 * @param critical whether it is critical
 * @param up whether it is up
 * @param latencyMs how long the check took, when up
 * @param error why it is down, when down
 */
public record ComponentResult(
    String name, boolean critical, boolean up, @Nullable Long latencyMs, @Nullable String error) {

  /** Error of a check that did not finish within the time limit. */
  public static final String TIMEOUT = "timeout";

  /** Checks that exactly one of latency and error is set. */
  public ComponentResult {
    Objects.requireNonNull(name, "name");
    if (up != (latencyMs != null) || up == (error != null)) {
      throw new IllegalArgumentException("An up result has a latency, a down result an error.");
    }
  }

  static ComponentResult up(HealthCheck check, long latencyMs) {
    return new ComponentResult(check.name(), check.critical(), true, latencyMs, null);
  }

  static ComponentResult down(HealthCheck check, String error) {
    return new ComponentResult(check.name(), check.critical(), false, null, error);
  }
}
