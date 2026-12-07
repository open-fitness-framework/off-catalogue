package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.publication.PublicationRejectedException;
import org.openfitnessframework.off.catalogue.publication.PublicationResult;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.Caller;
import org.openfitnessframework.off.catalogue.server.metrics.ServerMetrics;
import org.openfitnessframework.off.catalogue.server.upload.ContentDigestHeader;
import org.openfitnessframework.off.catalogue.server.upload.LimitedUpload;
import org.openfitnessframework.off.catalogue.server.upload.UploadAbortedException;
import org.openfitnessframework.off.catalogue.server.upload.UploadTooLargeException;
import org.openfitnessframework.off.catalogue.store.Artifact;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /v1/definitions} and {@code POST /v1/profiles}: a publisher publishes one assertion
 * definition or fitness profile as the raw JSON body. Token, role and headers are checked before
 * the body is read; the body (at most 1 MiB) is then checked by off-core through {@link
 * DocumentPublication} and stored exactly as received.
 */
public final class PublicationRoutes {

  private static final Logger LOG = LoggerFactory.getLogger(PublicationRoutes.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final long LIMIT = ArtifactStore.MAX_DATABASE_SIZE;

  /** The two kinds of document, with their endpoint and log event. */
  private enum Kind {
    DEFINITION("/v1/definitions"),
    PROFILE("/v1/profiles");

    private final String path;

    Kind(String path) {
      this.path = path;
    }

    /** The artifact type label and the {@code endpoint} of the log events. */
    String artifactType() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  private final DocumentPublication publication;
  private final ArtifactStore store;
  private final ArtifactRoutes artifacts;
  private final PublicUrls urls;
  private final Authenticator authenticator;

  /**
   * Creates the routes.
   *
   * @param publication the publication service
   * @param store the artifact store, for the metadata answer
   * @param artifacts the read routes, for the metadata answer
   * @param urls builder of the URLs handed out
   * @param authenticator checks the gateway token
   */
  public PublicationRoutes(
      DocumentPublication publication,
      ArtifactStore store,
      ArtifactRoutes artifacts,
      PublicUrls urls,
      Authenticator authenticator) {
    this.publication = Objects.requireNonNull(publication, "publication");
    this.store = Objects.requireNonNull(store, "store");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    this.urls = Objects.requireNonNull(urls, "urls");
    this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
  }

  /**
   * Registers the endpoints.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    for (Kind kind : Kind.values()) {
      routes.post(kind.path, ctx -> publish(ctx, kind));
    }
  }

  private void publish(Context ctx, Kind kind) {
    try {
      Caller caller = authenticator.authenticate(ctx);
      if (!caller.publisher()) {
        throw new ProblemException(
            ProblemCode.PUBLISHER_ROLE_REQUIRED, "Publishing needs the publisher role.");
      }
      checkContentEncoding(ctx);
      checkContentType(ctx);
      if (ctx.req().getContentLengthLong() > LIMIT) {
        throw tooLarge();
      }
      String expected = expectedDigest(ctx);
      byte[] body = body(ctx);
      PublicationResult result = publish(caller.asPublisher(), kind, body, expected);
      answer(ctx, kind, result);
    } catch (ProblemException e) {
      ServerMetrics.PUBLICATIONS
          .labelValues(kind.artifactType(), ServerMetrics.REJECTED, e.code().name())
          .inc();
      if (e.code() != ProblemCode.UPLOAD_INCOMPLETE) {
        logRejected(kind, e);
      }
      throw e;
    } catch (RuntimeException e) {
      ServerMetrics.PUBLICATIONS
          .labelValues(
              kind.artifactType(), ServerMetrics.REJECTED, ProblemCode.INTERNAL_ERROR.name())
          .inc();
      throw e;
    }
  }

  private PublicationResult publish(
      Publisher publisher, Kind kind, byte[] body, @Nullable String expected) {
    try {
      return kind == Kind.DEFINITION
          ? publication.publishDefinition(publisher, body, expected)
          : publication.publishProfile(publisher, body, expected);
    } catch (PublicationRejectedException e) {
      throw new ProblemException(code(e.reason()), detail(e.reason()), violations(e));
    } catch (StoreRejectedException e) {
      if (e.reason() == StoreRejectedException.Reason.VERSION_TAKEN) {
        throw new ProblemException(
            ProblemCode.VERSION_TAKEN,
            "This version of the id is already held with other bytes; publish a new version.");
      }
      throw UploadRoutes.refused(e);
    }
  }

  private void answer(Context ctx, Kind kind, PublicationResult result) {
    Artifact artifact =
        store.find(result.digest()).orElseThrow(() -> new IllegalStateException("not stored"));
    String outcome = result.stored() ? "stored" : "unchanged";
    ServerMetrics.PUBLICATIONS
        .labelValues(kind.artifactType(), outcome, ServerMetrics.NO_CODE)
        .inc();
    LOG.atInfo()
        .setMessage(kind == Kind.DEFINITION ? "definition.published" : "profile.published")
        .addKeyValue("digest", result.digest().toString())
        .addKeyValue("outcome", outcome)
        .log();
    ctx.status(result.stored() ? 201 : 200)
        .header("Location", urls.url("/v1/artifacts/sha256/" + result.digest().hex()))
        .header("Cache-Control", "no-store")
        .contentType("application/json")
        .result(JSON.writeValueAsBytes(artifacts.metadataBody(artifact)));
  }

  private static byte[] body(Context ctx) {
    try {
      return new LimitedUpload(ctx.req().getInputStream(), LIMIT, ctx.req().getContentLengthLong())
          .readAllBytes();
    } catch (UploadTooLargeException e) {
      throw tooLarge();
    } catch (UploadAbortedException e) {
      LOG.atInfo().setMessage("publication.aborted").addKeyValue("received", e.received()).log();
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The upload broke off.");
    } catch (IOException e) {
      // getInputStream itself failed: the connection is unusable
      LOG.atInfo().setMessage("publication.aborted").addKeyValue("received", 0L).log();
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The upload broke off.");
    }
  }

  private static List<ProblemException.Violation> violations(PublicationRejectedException e) {
    return e.violations().stream()
        .map(v -> new ProblemException.Violation(v.code(), v.pointer(), v.message()))
        .toList();
  }

  private static void logRejected(Kind kind, ProblemException e) {
    TreeSet<String> codes = new TreeSet<>();
    for (ProblemException.Violation v : e.violations()) {
      codes.add(v.code());
    }
    var line =
        LOG.atInfo()
            .setMessage("publication.rejected")
            .addKeyValue("endpoint", kind.artifactType())
            .addKeyValue("code", e.code().name());
    if (!codes.isEmpty()) {
      line = line.addKeyValue("violations", List.copyOf(codes));
    }
    line.log();
  }

  private static ProblemCode code(PublicationRejectedException.Reason reason) {
    return switch (reason) {
      case DIGEST_MISMATCH -> ProblemCode.DIGEST_MISMATCH;
      case INVALID_DEFINITION -> ProblemCode.INVALID_DEFINITION;
      case INVALID_PROFILE -> ProblemCode.INVALID_PROFILE;
      case UNRESOLVED_DEFINITION -> ProblemCode.UNRESOLVED_DEFINITION;
      case VERSION_TOO_LONG -> ProblemCode.VERSION_TOO_LONG;
      case ID_NOT_ACCEPTED -> ProblemCode.ID_NOT_ACCEPTED;
      case DEFINITION_WITHDRAWN -> ProblemCode.DEFINITION_WITHDRAWN;
    };
  }

  private static String detail(PublicationRejectedException.Reason reason) {
    return switch (reason) {
      case DIGEST_MISMATCH -> "The bytes do not match the Content-Digest header.";
      case INVALID_DEFINITION -> "off-core refuses the definition; see the violations.";
      case INVALID_PROFILE -> "off-core refuses the profile; see the violations.";
      case UNRESOLVED_DEFINITION ->
          "A requirement pins a definition the catalogue does not hold with that id and digest.";
      case VERSION_TOO_LONG -> "The version must have at most 255 characters.";
      case ID_NOT_ACCEPTED -> "The id must be an absolute URI of at most 2048 characters.";
      case DEFINITION_WITHDRAWN ->
          "A requirement pins a definition its publisher has withdrawn; see the violations.";
    };
  }

  private static void checkContentEncoding(Context ctx) {
    for (String header : headers(ctx, "Content-Encoding")) {
      for (String coding : header.split(",", -1)) {
        if (!coding.strip().equalsIgnoreCase("identity")) {
          throw new ProblemException(
              ProblemCode.UNSUPPORTED_CONTENT_ENCODING, "Compressed bodies are not accepted.");
        }
      }
    }
  }

  /**
   * Accepts {@code application/json} (case-insensitive) with at most the parameter {@code
   * charset=utf-8}.
   */
  private static void checkContentType(Context ctx) {
    List<String> values = headers(ctx, "Content-Type");
    if (values.size() != 1 || !isJson(values.get(0))) {
      throw new ProblemException(
          ProblemCode.UNSUPPORTED_MEDIA_TYPE,
          "The Content-Type must be application/json, optionally with charset=utf-8.");
    }
  }

  static boolean isJson(String value) {
    String[] parts = value.split(";", -1);
    if (!parts[0].strip().equalsIgnoreCase("application/json")) {
      return false;
    }
    for (int i = 1; i < parts.length; i++) {
      String parameter = parts[i].strip();
      int eq = parameter.indexOf('=');
      if (eq < 0) {
        return false;
      }
      String name = parameter.substring(0, eq).strip();
      String charset = parameter.substring(eq + 1).strip();
      if (charset.length() >= 2 && charset.startsWith("\"") && charset.endsWith("\"")) {
        charset = charset.substring(1, charset.length() - 1);
      }
      if (!name.equalsIgnoreCase("charset") || !charset.equalsIgnoreCase("utf-8")) {
        return false;
      }
    }
    return true;
  }

  private static @Nullable String expectedDigest(Context ctx) {
    try {
      Optional<String> expected =
          ContentDigestHeader.expectedSha256(headers(ctx, "Content-Digest"));
      return expected.orElse(null);
    } catch (IllegalArgumentException e) {
      throw new ProblemException(
          ProblemCode.INVALID_CONTENT_DIGEST,
          "Content-Digest must be a valid RFC 9530 dictionary with a 32-byte sha-256 member.");
    }
  }

  private static List<String> headers(Context ctx, String name) {
    return Collections.list(ctx.req().getHeaders(name));
  }

  private static ProblemException tooLarge() {
    return new ProblemException(
        ProblemCode.UPLOAD_TOO_LARGE, "A profile or definition must not be larger than 1 MiB.");
  }
}
