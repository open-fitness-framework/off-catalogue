package org.openfitnessframework.off.catalogue.server.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The gateway of the combined deployment, as configured for {@code ofc serve}.
 *
 * @param issuer the expected {@code iss}
 * @param audience the expected {@code aud}
 * @param jwksUrl the gateway's JWKS URL (checked)
 * @param roleClaim name of the role claim, default {@code roles}
 * @param roleValue the value that makes a caller a publisher, default {@code ofc:publish}
 * @param labelClaim name of the publisher label claim, or null for no labels
 * @param jwksMaxAge how long a fetched JWKS may be used
 */
public record GatewaySettings(
    String issuer,
    String audience,
    URI jwksUrl,
    String roleClaim,
    String roleValue,
    @Nullable String labelClaim,
    Duration jwksMaxAge) {

  /** Default role claim. */
  public static final String DEFAULT_ROLE_CLAIM = "roles";

  /** Default role value. */
  public static final String DEFAULT_ROLE_VALUE = "ofc:publish";

  /** Validates. */
  public GatewaySettings {
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(audience, "audience");
    Objects.requireNonNull(jwksUrl, "jwksUrl");
    Objects.requireNonNull(roleClaim, "roleClaim");
    Objects.requireNonNull(roleValue, "roleValue");
    Objects.requireNonNull(jwksMaxAge, "jwksMaxAge");
  }
}
