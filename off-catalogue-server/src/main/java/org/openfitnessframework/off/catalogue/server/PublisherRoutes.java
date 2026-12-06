package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.util.Objects;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.Caller;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /v1/publisher}: the one authenticated {@code GET}. Publishers check their gateway
 * token before they publish: the answer names their {@code sub}, whether they have the publisher
 * role and their public label.
 */
public final class PublisherRoutes {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final Authenticator authenticator;

  /**
   * Creates the routes.
   *
   * @param authenticator checks the gateway token
   */
  public PublisherRoutes(Authenticator authenticator) {
    this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
  }

  /**
   * Registers the endpoint.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/v1/publisher", this::publisher);
  }

  private void publisher(Context ctx) {
    Caller caller = authenticator.authenticate(ctx);
    ObjectNode body = JSON.createObjectNode();
    body.put("sub", caller.sub());
    body.put("publisher", caller.publisher());
    String label = caller.label();
    if (label != null) {
      body.put("label", label);
    }
    ctx.status(200)
        .header("Cache-Control", "no-store")
        .contentType("application/json")
        .result(JSON.writeValueAsBytes(body));
  }
}
