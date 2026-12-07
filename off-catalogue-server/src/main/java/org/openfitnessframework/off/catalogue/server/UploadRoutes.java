package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.gateway.Authenticator;
import org.openfitnessframework.off.catalogue.server.gateway.Caller;
import org.openfitnessframework.off.catalogue.server.metrics.ServerMetrics;
import org.openfitnessframework.off.catalogue.server.upload.ContentDigestHeader;
import org.openfitnessframework.off.catalogue.server.upload.LimitedUpload;
import org.openfitnessframework.off.catalogue.server.upload.UploadAbortedException;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.server.upload.UploadTooLargeException;
import org.openfitnessframework.off.catalogue.store.Artifact;
import org.openfitnessframework.off.catalogue.store.ArtifactIds;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.StoreResult;
import org.openfitnessframework.off.catalogue.store.Tombstone;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /v1/artifacts}: a publisher uploads one evidence file, method, schema, schema bundle,
 * codelist or configuration as the raw request body. Every check that does not need the bytes runs
 * before the body is read; the bytes then stream through {@link ArtifactStore}, which keeps them
 * exactly as received.
 */
public final class UploadRoutes {

  private static final Logger LOG = LoggerFactory.getLogger(UploadRoutes.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ArtifactStore store;
  private final ArtifactRoutes artifacts;
  private final PublicUrls urls;
  private final Authenticator authenticator;
  private final UploadSettings settings;
  private final Semaphore slots;

  /**
   * Creates the routes.
   *
   * @param store the artifact store
   * @param artifacts the read routes, for the metadata answer
   * @param urls builder of the URLs handed out
   * @param authenticator checks the gateway token
   * @param settings size limits, allowlists and concurrency
   */
  public UploadRoutes(
      ArtifactStore store,
      ArtifactRoutes artifacts,
      PublicUrls urls,
      Authenticator authenticator,
      UploadSettings settings) {
    this.store = Objects.requireNonNull(store, "store");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    this.urls = Objects.requireNonNull(urls, "urls");
    this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.slots = new Semaphore(settings.concurrency());
  }

  /**
   * Registers the endpoint.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.post("/v1/artifacts", this::upload);
  }

  private void upload(Context ctx) {
    String typeLabel = ServerMetrics.UNKNOWN_TYPE;
    try {
      Caller caller = authenticator.authenticate(ctx);
      if (!caller.publisher()) {
        throw new ProblemException(
            ProblemCode.PUBLISHER_ROLE_REQUIRED, "Uploading needs the publisher role.");
      }
      QueryParameters query = QueryParameters.parse(ctx.queryString());
      ArtifactType type = artifactType(query);
      typeLabel = type.specName();
      String id = id(query, type);
      checkContentEncoding(ctx);
      String mediaType = mediaType(ctx, type);
      long limit = settings.maxBytes(type);
      long contentLength = ctx.req().getContentLengthLong();
      if (contentLength > limit) {
        throw tooLarge(type, limit);
      }
      String expected = expectedDigest(ctx);
      if (!slots.tryAcquire()) {
        throw new ProblemException(
            ProblemCode.TOO_MANY_UPLOADS, "Too many uploads are in progress. Try again later.");
      }
      ServerMetrics.UPLOADS_IN_PROGRESS.inc();
      try {
        store(ctx, caller, new StoreRequest(type.specName(), mediaType, id, expected), limit);
      } finally {
        ServerMetrics.UPLOADS_IN_PROGRESS.dec();
        slots.release();
      }
    } catch (ProblemException e) {
      ServerMetrics.UPLOADS.labelValues(typeLabel, ServerMetrics.REJECTED, e.code().name()).inc();
      if (e.code() != ProblemCode.UPLOAD_INCOMPLETE) {
        LOG.atInfo()
            .setMessage("artifact.upload_rejected")
            .addKeyValue("code", e.code().name())
            .log();
      }
      throw e;
    } catch (RuntimeException e) {
      ServerMetrics.UPLOADS
          .labelValues(typeLabel, ServerMetrics.REJECTED, ProblemCode.INTERNAL_ERROR.name())
          .inc();
      throw e;
    }
  }

  private void store(Context ctx, Caller caller, StoreRequest request, long limit) {
    ArtifactType type =
        ArtifactType.fromSpecName(request.artifactType()).orElseThrow(IllegalStateException::new);
    StoreResult result;
    try {
      InputStream body = ctx.req().getInputStream();
      result =
          store.store(
              caller.asPublisher(),
              request,
              new LimitedUpload(body, limit, ctx.req().getContentLengthLong()));
    } catch (StoreRejectedException e) {
      throw refused(e);
    } catch (UploadTooLargeException e) {
      throw tooLarge(type, limit);
    } catch (UploadAbortedException e) {
      ServerMetrics.UPLOAD_BYTES.labelValues(type.specName()).inc(e.received());
      LOG.atInfo()
          .setMessage("artifact.upload_aborted")
          .addKeyValue("artifactType", type.specName())
          .addKeyValue("received", e.received())
          .log();
      throw new ProblemException(ProblemCode.UPLOAD_INCOMPLETE, "The upload broke off.");
    } catch (BlobStoreUnavailableException e) {
      ArtifactRoutes.logUnavailable(e);
      throw new ProblemException(
          ProblemCode.BLOB_STORE_UNAVAILABLE, "The blob store is unavailable. Try again later.");
    } catch (IOException e) {
      // Not the client's stream (that is UploadAbortedException): the temporary file failed
      LOG.atError()
          .setMessage("upload.temporary_storage_failed")
          .addKeyValue("error", e.getClass().getName())
          .log();
      throw new ProblemException(
          ProblemCode.TEMPORARY_STORAGE_UNAVAILABLE,
          "The upload cannot be buffered right now. Try again later.");
    }
    Artifact artifact =
        store.find(result.digest()).orElseThrow(() -> new IllegalStateException("not stored"));
    String outcome = result.outcome().name().toLowerCase(Locale.ROOT);
    ServerMetrics.UPLOADS
        .labelValues(artifact.type().specName(), outcome, ServerMetrics.NO_CODE)
        .inc();
    ServerMetrics.UPLOAD_BYTES.labelValues(artifact.type().specName()).inc(artifact.size());
    LOG.atInfo()
        .setMessage("artifact.uploaded")
        .addKeyValue("digest", artifact.digest().toString())
        .addKeyValue("artifactType", artifact.type().specName())
        .addKeyValue("size", artifact.size())
        .addKeyValue("outcome", outcome)
        .log();
    boolean created = result.outcome() != StoreResult.Outcome.UNCHANGED;
    ctx.status(created ? 201 : 200)
        .header("Location", urls.url("/v1/artifacts/sha256/" + artifact.digest().hex()))
        .header("Cache-Control", "no-store")
        .contentType("application/json")
        .result(JSON.writeValueAsBytes(artifacts.metadataBody(artifact)));
  }

  private static ArtifactType artifactType(QueryParameters query) {
    String name = ArtifactRoutes.single(query, "artifactType", ProblemCode.INVALID_ARTIFACT_TYPE);
    if (name == null) {
      throw new ProblemException(
          ProblemCode.MISSING_PARAMETER, "The parameter artifactType is missing.");
    }
    ArtifactType type =
        ArtifactType.fromSpecName(name)
            .orElseThrow(() ->
                new ProblemException(
                    ProblemCode.INVALID_ARTIFACT_TYPE,
                    "artifactType must be one of the nine artifact types."));
    if (!UploadSettings.UPLOAD_TYPES.contains(type)) {
      throw new ProblemException(
          ProblemCode.ARTIFACT_TYPE_NOT_ACCEPTED,
          "This endpoint does not accept " + type.specName() + " artifacts.");
    }
    return type;
  }

  private static @Nullable String id(QueryParameters query, ArtifactType type) {
    String id = ArtifactRoutes.single(query, "id", ProblemCode.INVALID_ARTIFACT_ID);
    if (!type.hasIds()) {
      if (id != null) {
        throw new ProblemException(
            ProblemCode.ID_NOT_ALLOWED, "Evidence is held by digest only, without an id.");
      }
      return null;
    }
    if (id == null) {
      throw new ProblemException(ProblemCode.MISSING_PARAMETER, "The parameter id is missing.");
    }
    if (!ArtifactIds.isValid(id)) {
      throw new ProblemException(
          ProblemCode.INVALID_ARTIFACT_ID,
          "The id must be an absolute URI of at most 2048 characters.");
    }
    return id;
  }

  static void checkContentEncoding(Context ctx) {
    for (String header : headers(ctx, "Content-Encoding")) {
      for (String coding : header.split(",", -1)) {
        if (!coding.strip().equalsIgnoreCase("identity")) {
          throw new ProblemException(
              ProblemCode.UNSUPPORTED_CONTENT_ENCODING, "Compressed uploads are not accepted.");
        }
      }
    }
  }

  private String mediaType(Context ctx, ArtifactType type) {
    List<String> values = headers(ctx, "Content-Type");
    String essence = values.size() == 1 ? UploadSettings.essence(values.get(0)) : null;
    if (essence != null && UploadSettings.ACTIVE_CONTENT.contains(essence)) {
      throw new ProblemException(
          ProblemCode.ACTIVE_CONTENT_NOT_ACCEPTED,
          "HTML, XHTML, SVG and JavaScript are never accepted.");
    }
    if (essence == null || !settings.allows(type, essence)) {
      throw new ProblemException(
          ProblemCode.UNSUPPORTED_MEDIA_TYPE,
          "The Content-Type is not on the list for " + type.specName() + ".");
    }
    return values.get(0);
  }

  static @Nullable String expectedDigest(Context ctx) {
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

  static List<String> headers(Context ctx, String name) {
    return Collections.list(ctx.req().getHeaders(name));
  }

  /** PROJ-12 AC-16: the bytes of a deleted digest, whatever id or type the request names. */
  static ProblemException deleted(StoreRejectedException e) {
    Tombstone tombstone = e.tombstone();
    if (tombstone == null) {
      throw new IllegalStateException("ARTIFACT_DELETED without a tombstone");
    }
    return Problems.deleted(tombstone, 409);
  }

  private static ProblemException tooLarge(ArtifactType type, long limit) {
    return new ProblemException(
        ProblemCode.UPLOAD_TOO_LARGE,
        "A " + type.specName() + " must not be larger than " + limit + " bytes.");
  }

  static ProblemException refused(StoreRejectedException e) {
    return switch (e.reason()) {
      case ARTIFACT_DELETED -> deleted(e);
      case ID_OWNED_BY_ANOTHER_PUBLISHER ->
          new ProblemException(
              ProblemCode.ID_OWNED_BY_ANOTHER_PUBLISHER, "The id belongs to another publisher.");
      case ID_WITHOUT_OWNER ->
          new ProblemException(
              ProblemCode.ID_WITHOUT_OWNER,
              "The id has no owner yet; an operator has to assign one.");
      case CONFLICTING_ID_TYPE ->
          new ProblemException(
              ProblemCode.CONFLICTING_ID_TYPE,
              "The id already holds artifacts of another artifact type.");
      case CONFLICTING_TYPE ->
          new ProblemException(
              ProblemCode.CONFLICTING_DIGEST,
              "These bytes are already held with another artifact type or media type.");
      case DIGEST_MISMATCH ->
          new ProblemException(
              ProblemCode.DIGEST_MISMATCH, "The bytes do not match the Content-Digest header.");
      // Checked before the store is called; kept so that every reason has an answer
      case INVALID_MEDIA_TYPE ->
          new ProblemException(ProblemCode.UNSUPPORTED_MEDIA_TYPE, "Invalid Content-Type.");
      case UNKNOWN_ARTIFACT_TYPE ->
          new ProblemException(ProblemCode.INVALID_ARTIFACT_TYPE, "Unknown artifact type.");
      case ID_REQUIRED ->
          new ProblemException(ProblemCode.MISSING_PARAMETER, "The parameter id is missing.");
      case INVALID_ID ->
          new ProblemException(ProblemCode.INVALID_ARTIFACT_ID, "The id is invalid.");
      case ID_NOT_ALLOWED ->
          new ProblemException(ProblemCode.ID_NOT_ALLOWED, "Evidence has no id.");
      case INVALID_EXPECTED_DIGEST ->
          new ProblemException(ProblemCode.INVALID_CONTENT_DIGEST, "Invalid Content-Digest.");
      case TOO_LARGE ->
          new ProblemException(ProblemCode.UPLOAD_TOO_LARGE, "The upload is too large.");
      // Only profiles and definitions carry a version; they are refused before the store
      case VERSION_TAKEN, INVALID_DOCUMENT ->
          new ProblemException(
              ProblemCode.ARTIFACT_TYPE_NOT_ACCEPTED,
              "Profiles and definitions have own endpoints.");
    };
  }
}
