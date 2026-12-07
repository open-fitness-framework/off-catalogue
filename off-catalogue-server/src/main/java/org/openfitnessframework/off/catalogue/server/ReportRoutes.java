package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.IssuerJwksFetcher;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRefusedException;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.Caller;
import org.openfitnessframework.off.catalogue.server.metrics.ServerMetrics;
import org.openfitnessframework.off.catalogue.server.upload.LimitedUpload;
import org.openfitnessframework.off.catalogue.server.upload.UploadAbortedException;
import org.openfitnessframework.off.catalogue.server.upload.UploadTooLargeException;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /v1/reports} (PROJ-7): a publisher publishes one signed report as the raw JWS. Token,
 * role and headers are checked before the body is read; the body (at most 1 MiB) then goes to
 * {@link ReportIngest}, which verifies it with off-core and the issuer's published key and stores
 * it exactly as received.
 */
public final class ReportRoutes {

  private static final Logger LOG = LoggerFactory.getLogger(ReportRoutes.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ReportIngest ingest;
  private final ArtifactRoutes artifacts;
  private final PublicUrls urls;
  private final Authenticator authenticator;

  /**
   * Creates the routes.
   *
   * @param ingest the report ingest
   * @param artifacts the read routes, for the metadata answer
   * @param urls builder of the URLs handed out
   * @param authenticator checks the gateway token
   */
  public ReportRoutes(
      ReportIngest ingest, ArtifactRoutes artifacts, PublicUrls urls, Authenticator authenticator) {
    this.ingest = Objects.requireNonNull(ingest, "ingest");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    this.urls = Objects.requireNonNull(urls, "urls");
    this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
  }

  /**
   * Registers the endpoint.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.post("/v1/reports", this::ingest);
  }

  private void ingest(Context ctx) {
    try {
      Caller caller = authenticator.authenticate(ctx);
      if (!caller.publisher()) {
        throw new ProblemException(
            ProblemCode.PUBLISHER_ROLE_REQUIRED, "Publishing reports needs the publisher role.");
      }
      UploadRoutes.checkContentEncoding(ctx);
      checkMediaType(ctx);
      long contentLength = ctx.req().getContentLengthLong();
      if (contentLength > ReportIngest.MAX_BYTES) {
        throw tooLarge();
      }
      String expected = UploadRoutes.expectedDigest(ctx);
      byte[] jws = read(ctx, contentLength);
      ReportIngest.Ingested result = ingest(caller, jws, expected);
      String outcome = result.created() ? "stored" : "unchanged";
      ServerMetrics.REPORTS_INGESTED.labelValues(outcome, ServerMetrics.NO_CODE).inc();
      LOG.atInfo()
          .setMessage("report.ingested")
          .addKeyValue("digest", result.artifact().digest().toString())
          .addKeyValue("issuer", IssuerJwksFetcher.describe(result.report().issuer()))
          .addKeyValue("outcome", outcome)
          .log();
      ctx.status(result.created() ? 201 : 200)
          .header("Location", urls.url("/v1/artifacts/sha256/" + result.artifact().digest().hex()))
          .header("Cache-Control", "no-store")
          .contentType("application/json")
          .result(JSON.writeValueAsBytes(artifacts.metadataBody(result.artifact())));
    } catch (ProblemException e) {
      ServerMetrics.REPORTS_INGESTED.labelValues(ServerMetrics.REJECTED, e.code().name()).inc();
      List<String> violations =
          e.violations().stream().map(ProblemException.Violation::code).distinct().toList();
      var line = LOG.atInfo().setMessage("report.rejected").addKeyValue("code", e.code().name());
      if (!violations.isEmpty()) {
        line = line.addKeyValue("violations", violations);
      }
      line.log();
      throw e;
    } catch (RuntimeException e) {
      ServerMetrics.REPORTS_INGESTED
          .labelValues(ServerMetrics.REJECTED, ProblemCode.INTERNAL_ERROR.name())
          .inc();
      throw e;
    }
  }

  private static void checkMediaType(Context ctx) {
    List<String> values = UploadRoutes.headers(ctx, "Content-Type");
    if (values.size() != 1 || !values.get(0).strip().equalsIgnoreCase(ReportIngest.MEDIA_TYPE)) {
      throw new ProblemException(
          ProblemCode.UNSUPPORTED_MEDIA_TYPE,
          "A report is sent as Content-Type application/vc+jwt, without parameters.");
    }
  }

  private static byte[] read(Context ctx, long contentLength) {
    try {
      return new LimitedUpload(ctx.req().getInputStream(), ReportIngest.MAX_BYTES, contentLength)
          .readAllBytes();
    } catch (UploadTooLargeException e) {
      throw tooLarge();
    } catch (UploadAbortedException e) {
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The upload broke off.");
    } catch (IOException e) {
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The upload broke off.");
    }
  }

  private ReportIngest.Ingested ingest(Caller caller, byte[] jws, @Nullable String expected) {
    try {
      return ingest.ingest(caller.asPublisher(), jws, expected);
    } catch (ReportRefusedException e) {
      throw refused(e);
    } catch (StoreRejectedException e) {
      throw switch (e.reason()) {
        case DIGEST_MISMATCH ->
            new ProblemException(
                ProblemCode.DIGEST_MISMATCH, "The bytes do not match the Content-Digest header.");
        case CONFLICTING_TYPE ->
            new ProblemException(
                ProblemCode.CONFLICTING_DIGEST,
                "These bytes are already held with another artifact type or media type.");
        case CONFLICTING_ID_TYPE ->
            new ProblemException(
                ProblemCode.CONFLICTING_ID_TYPE,
                "The report id already holds artifacts of another artifact type.");
        case INVALID_ID, ID_REQUIRED ->
            new ProblemException(
                ProblemCode.REPORT_ID_NOT_ACCEPTED,
                "The credential id must be an absolute URI of at most 2048 characters.");
        case TOO_LARGE -> tooLarge();
        case ARTIFACT_DELETED -> UploadRoutes.deleted(e);
        // Report ids have no owner, and the ingest sets type and media type itself
        case ID_OWNED_BY_ANOTHER_PUBLISHER,
            ID_WITHOUT_OWNER,
            ID_NOT_ALLOWED,
            INVALID_MEDIA_TYPE,
            UNKNOWN_ARTIFACT_TYPE,
            INVALID_EXPECTED_DIGEST,
            VERSION_TAKEN,
            INVALID_DOCUMENT ->
            new IllegalStateException("Unexpected store refusal " + e.reason());
      };
    }
  }

  private static ProblemException refused(ReportRefusedException e) {
    return switch (e.reason()) {
      case VIOLATIONS ->
          new ProblemException(
              ProblemCode.REPORT_REJECTED,
              e.getMessage() == null ? "The report was refused." : e.getMessage(),
              e.violations().stream()
                  .map(v ->
                      new ProblemException.Violation(v.code().name(), v.pointer(), v.message()))
                  .toList());
      case ISSUER_JWKS_UNUSABLE ->
          new ProblemException(
              ProblemCode.ISSUER_JWKS_UNUSABLE,
              "The issuer publishes no usable JWKS at its issuer URI.");
      case ISSUER_JWKS_UNAVAILABLE ->
          new ProblemException(
              ProblemCode.ISSUER_JWKS_UNAVAILABLE,
              "The issuer's JWKS cannot be fetched right now. Try again later.");
      case ID_NOT_ACCEPTED ->
          new ProblemException(
              ProblemCode.REPORT_ID_NOT_ACCEPTED,
              "The credential id must be an absolute URI of at most 2048 characters.");
    };
  }

  private static ProblemException tooLarge() {
    return new ProblemException(
        ProblemCode.UPLOAD_TOO_LARGE, "A report must not be larger than 1 MiB (1048576 bytes).");
  }
}
