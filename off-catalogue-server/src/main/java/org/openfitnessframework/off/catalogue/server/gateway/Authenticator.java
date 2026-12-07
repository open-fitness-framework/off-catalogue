package org.openfitnessframework.off.catalogue.server.gateway;

import io.javalin.http.Context;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.openfitnessframework.off.catalogue.server.ProblemCode;
import org.openfitnessframework.off.catalogue.server.ProblemException;
import org.openfitnessframework.off.catalogue.server.QueryParameters;
import org.openfitnessframework.off.catalogue.server.logging.RequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns the {@code Authorization} header of a request into a {@link Caller}, or ends the request:
 * {@code 503 GATEWAY_NOT_CONFIGURED} without a gateway, {@code 401 AUTHENTICATION_FAILED} for any
 * token problem, {@code 503 GATEWAY_JWKS_UNAVAILABLE} without a usable gateway JWKS.
 */
public abstract class Authenticator {

  /** The longest {@code Authorization} header looked at: 8 KiB. */
  public static final int MAX_HEADER_LENGTH = 8 * 1024;

  private static final Logger LOG = LoggerFactory.getLogger(Authenticator.class);

  private static final Pattern B64TOKEN = Pattern.compile("[A-Za-z0-9\\-._~+/]+=*");

  private Authenticator() {}

  /**
   * Checks the request's token.
   *
   * @param ctx the request
   * @return the caller
   * @throws ProblemException with the problem response
   */
  public abstract Caller authenticate(Context ctx);

  /**
   * Whether a gateway is configured.
   *
   * @return false if every authenticated endpoint answers {@code 503}
   */
  public abstract boolean configured();

  /**
   * Without a gateway: every authenticated endpoint answers {@code 503}.
   *
   * @return the authenticator
   */
  public static Authenticator notConfigured() {
    return new Authenticator() {
      @Override
      public Caller authenticate(Context ctx) {
        throw new ProblemException(
            ProblemCode.GATEWAY_NOT_CONFIGURED,
            "No gateway is configured: writes are switched off on this catalogue.");
      }

      @Override
      public boolean configured() {
        return false;
      }
    };
  }

  /**
   * With a gateway.
   *
   * @param verifier checks the token
   * @param clock the current time for {@code exp} and {@code nbf}
   * @return the authenticator
   */
  public static Authenticator gateway(TokenVerifier verifier, Clock clock) {
    Objects.requireNonNull(verifier, "verifier");
    Objects.requireNonNull(clock, "clock");
    return new Authenticator() {
      @Override
      public Caller authenticate(Context ctx) {
        try {
          Caller caller = verifier.verify(bearerToken(ctx), clock.instant());
          RequestContext.publisher(caller.sub());
          ctx.attribute(RequestContext.PUBLISHER, caller.sub());
          return caller;
        } catch (TokenRejectedException e) {
          LOG.atInfo().setMessage("gateway.token_rejected").addKeyValue("check", e.check()).log();
          throw new ProblemException(
              ProblemCode.AUTHENTICATION_FAILED, "A valid gateway token is required.");
        } catch (JwksUnavailableException e) {
          throw new ProblemException(
              ProblemCode.GATEWAY_JWKS_UNAVAILABLE,
              "The gateway keys are unavailable. Try again later.");
        }
      }

      @Override
      public boolean configured() {
        return true;
      }
    };
  }

  /** The token of the one {@code Authorization: Bearer} header (EC-1, EC-2). */
  static String bearerToken(Context ctx) throws TokenRejectedException {
    List<String> headers = Collections.list(ctx.req().getHeaders("Authorization"));
    if (headers.isEmpty()) {
      throw new TokenRejectedException("missing");
    }
    if (headers.size() > 1) {
      throw new TokenRejectedException("multiple_headers");
    }
    if (!QueryParameters.parse(ctx.queryString()).all("access_token").isEmpty()) {
      throw new TokenRejectedException("query_token");
    }
    String header = headers.get(0);
    if (header.length() > MAX_HEADER_LENGTH) {
      throw new TokenRejectedException("too_long");
    }
    int space = header.indexOf(' ');
    if (space < 0 || !header.substring(0, space).equalsIgnoreCase("Bearer")) {
      throw new TokenRejectedException("scheme");
    }
    String token = header.substring(space + 1).strip();
    if (!B64TOKEN.matcher(token).matches()) {
      throw new TokenRejectedException("malformed");
    }
    return token;
  }
}
