package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.util.Objects;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.Caller;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Withdrawals;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code PUT} and {@code DELETE /v1/artifacts/sha256/{hex}/withdrawal} (PROJ-12): a publisher
 * withdraws a digest from search or reinstates it. Both answer the metadata of the digest. A
 * withdrawal only hides the digest from search; it is not a revocation and changes no evaluation.
 */
public final class WithdrawalRoutes {

  private static final Logger LOG = LoggerFactory.getLogger(WithdrawalRoutes.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PATH = "/v1/artifacts/sha256/{hex}/withdrawal";

  private final Withdrawals withdrawals;
  private final ArtifactRoutes artifacts;
  private final Authenticator authenticator;

  /**
   * Creates the routes.
   *
   * @param withdrawals the withdrawal service
   * @param artifacts the artifact routes, for the metadata JSON
   * @param authenticator checks the gateway token
   */
  public WithdrawalRoutes(
      Withdrawals withdrawals, ArtifactRoutes artifacts, Authenticator authenticator) {
    this.withdrawals = Objects.requireNonNull(withdrawals, "withdrawals");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
  }

  /**
   * Registers the endpoints.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.put(PATH, ctx -> change(ctx, true));
    routes.delete(PATH, ctx -> change(ctx, false));
  }

  private void change(Context ctx, boolean withdraw) {
    String publisher = null;
    try {
      Caller caller = authenticator.authenticate(ctx);
      publisher = Publisher.quote(caller.sub());
      if (!caller.publisher()) {
        throw new ProblemException(
            ProblemCode.PUBLISHER_ROLE_REQUIRED, "Withdrawing needs the publisher role.");
      }
      Sha256 digest =
          Sha256.parse(ctx.pathParam("hex"))
              .orElseThrow(() ->
                  new ProblemException(
                      ProblemCode.INVALID_DIGEST,
                      "The digest must be 64 lowercase hexadecimal characters."));
      Withdrawals.Result result;
      try {
        result =
            withdraw
                ? withdrawals.withdraw(caller.sub(), digest)
                : withdrawals.reinstate(caller.sub(), digest);
      } catch (Withdrawals.RefusedException e) {
        throw switch (e.reason()) {
          case NOT_FOUND ->
              new ProblemException(
                  ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this digest.");
          case NOT_PERMITTED ->
              new ProblemException(
                  ProblemCode.WITHDRAWAL_NOT_PERMITTED,
                  e.getMessage() == null ? "Not permitted." : e.getMessage());
        };
      }
      ctx.status(200)
          .header("Cache-Control", "no-store")
          .contentType("application/json")
          .result(JSON.writeValueAsBytes(artifacts.metadataBody(result.artifact())));
    } catch (ProblemException e) {
      String event = withdraw ? "artifact.withdrawal_rejected" : "artifact.reinstatement_rejected";
      if (publisher == null) {
        LOG.info("{} code={}", event, e.code());
      } else {
        LOG.info("{} code={} publisher={}", event, e.code(), publisher);
      }
      throw e;
    }
  }
}
