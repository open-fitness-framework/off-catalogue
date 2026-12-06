package org.openfitnessframework.off.catalogue.health;

import java.util.Objects;
import org.openfitnessframework.off.catalogue.jwks.JwksCache;

/**
 * Component {@code gateway-jwks} (never critical, only with a gateway): the gateway JWKS cache
 * holds a copy younger than its max age, so gateway tokens can be checked. No network call.
 */
public final class GatewayJwksHealth implements HealthCheck {

  /** The component's name. */
  public static final String NAME = "gateway-jwks";

  private final JwksCache cache;

  /**
   * Creates the check.
   *
   * @param cache the gateway JWKS cache of PROJ-5
   */
  public GatewayJwksHealth(JwksCache cache) {
    this.cache = Objects.requireNonNull(cache, "cache");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return false;
  }

  @Override
  public void check() throws ComponentDownException {
    if (!cache.hasUsableCopy()) {
      throw new ComponentDownException("no gateway JWKS copy younger than the max age");
    }
  }
}
