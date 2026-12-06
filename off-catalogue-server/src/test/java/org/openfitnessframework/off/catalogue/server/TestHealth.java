package org.openfitnessframework.off.catalogue.server;

import java.util.List;
import org.openfitnessframework.off.catalogue.health.HealthChecks;

/** Health endpoints for route tests that do not test them: no components, always ready. */
public final class TestHealth {

  private TestHealth() {}

  /**
   * Health routes without components and without a token.
   *
   * @return the routes
   */
  public static HealthRoutes alwaysReady() {
    return new HealthRoutes(
        new HealthChecks(List.of()), HealthToken.none(), new BuildInfo("test", "test"));
  }
}
