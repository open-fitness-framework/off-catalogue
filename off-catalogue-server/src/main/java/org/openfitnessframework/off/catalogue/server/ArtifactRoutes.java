package org.openfitnessframework.off.catalogue.server;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.ingest.ReportInfo;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.store.Artifact;
import org.openfitnessframework.off.catalogue.store.ArtifactIds;
import org.openfitnessframework.off.catalogue.store.ArtifactRef;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.BlobNotFoundException;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.DocumentSummary;
import org.openfitnessframework.off.catalogue.store.InvalidCursorException;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.Tombstone;
import org.openfitnessframework.off.catalogue.store.VersionsPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The artifact endpoints: bytes ({@code /artifacts/sha256/{hex}}), resolution by id + digest,
 * metadata of a digest and the versions of an id. Translates between HTTP and {@link
 * ArtifactStore}; no storage logic here.
 */
public final class ArtifactRoutes {

  /** Most ids listed in the metadata of a digest. */
  public static final int MAX_IDS = 100;

  /** Default page size of the versions list. */
  public static final int DEFAULT_LIMIT = 100;

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactRoutes.class);
  private static final String IMMUTABLE = "public, max-age=31536000, immutable";
  private static final String JSON_TYPE = "application/json";
  private static final int BUFFER_SIZE = 64 * 1024;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ArtifactStore store;
  private final PublicUrls urls;
  private final @Nullable ReportRecords reports;

  /**
   * Creates the routes without report objects in the metadata.
   *
   * @param store the artifact store
   * @param urls builder of the URLs handed out
   */
  public ArtifactRoutes(ArtifactStore store, PublicUrls urls) {
    this(store, urls, null);
  }

  /**
   * Creates the routes.
   *
   * @param store the artifact store
   * @param urls builder of the URLs handed out
   * @param reports the report rows, for the report objects in the metadata
   */
  public ArtifactRoutes(ArtifactStore store, PublicUrls urls, @Nullable ReportRecords reports) {
    this.store = Objects.requireNonNull(store, "store");
    this.urls = Objects.requireNonNull(urls, "urls");
    this.reports = reports;
  }

  /**
   * Registers the endpoints.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/artifacts/sha256/{hex}", ctx -> bytes(ctx, false));
    routes.head("/artifacts/sha256/{hex}", ctx -> bytes(ctx, true));
    routes.get("/v1/artifacts/resolve", this::resolve);
    routes.get("/v1/artifacts/sha256/{hex}", this::metadata);
    routes.get("/v1/artifacts", this::versions);
  }

  // --- GET/HEAD /artifacts/sha256/{hex} ---

  private void bytes(Context ctx, boolean head) {
    Artifact artifact = findOr404(pathDigest(ctx));
    String etag = "\"" + artifact.digest().hex() + "\"";
    HttpServletResponse res = ctx.res();
    res.setHeader("ETag", etag);
    res.setHeader("Cache-Control", IMMUTABLE);
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
    res.setHeader("Accept-Ranges", "none");
    if (matches(ctx.header("If-None-Match"), etag)) {
      ctx.status(304);
      return;
    }
    InputStream content = null;
    try {
      if (head) {
        if (!store.bytesAvailable(artifact)) {
          throw bytesMissing(artifact);
        }
      } else {
        content = store.open(artifact);
      }
    } catch (BlobNotFoundException e) {
      // EC-8: deleted for a legal reason since it was found
      refuseIfDeleted(artifact.digest());
      throw bytesMissing(artifact);
    } catch (BlobStoreUnavailableException e) {
      throw blobStoreUnavailable(e);
    }
    res.setHeader("Repr-Digest", "sha-256=:" + artifact.digest().base64() + ":");
    res.setStatus(200);
    res.setContentType(artifact.mediaType());
    res.setContentLengthLong(artifact.size());
    if (content != null) {
      stream(content, res, artifact);
    }
  }

  private static void stream(InputStream content, HttpServletResponse res, Artifact artifact) {
    try (InputStream in = content) {
      OutputStream out = res.getOutputStream();
      byte[] buffer = new byte[BUFFER_SIZE];
      int n;
      while (true) {
        try {
          n = in.read(buffer);
        } catch (IOException e) {
          // The headers are sent: the response can only be cut short
          LOG.atWarn()
              .setMessage("blob_store.read_failed")
              .addKeyValue("digest", artifact.digest().toString())
              .addKeyValue("error", e.getClass().getName())
              .log();
          throw new java.io.UncheckedIOException(e);
        }
        if (n < 0) {
          break;
        }
        out.write(buffer, 0, n);
      }
      out.flush();
    } catch (IOException e) {
      // EC-2: the client went away; closing the stream releases the blob store connection
      LOG.atDebug()
          .setMessage("artifact.download_aborted")
          .addKeyValue("digest", artifact.digest().toString())
          .log();
    }
  }

  private static boolean matches(@Nullable String ifNoneMatch, String etag) {
    if (ifNoneMatch == null) {
      return false;
    }
    for (String candidate : ifNoneMatch.split(",", -1)) {
      String tag = candidate.trim();
      if (tag.startsWith("W/")) {
        tag = tag.substring(2);
      }
      if (tag.equals("*") || tag.equals(etag)) {
        return true;
      }
    }
    return false;
  }

  private static ProblemException bytesMissing(Artifact artifact) {
    LOG.atError()
        .setMessage("artifact.bytes_missing")
        .addKeyValue("digest", artifact.digest().toString())
        .addKeyValue("error", BlobNotFoundException.class.getName())
        .log();
    return new ProblemException(
        ProblemCode.ARTIFACT_BYTES_MISSING, "The bytes of this artifact are missing.");
  }

  private static ProblemException blobStoreUnavailable(BlobStoreUnavailableException e) {
    logUnavailable(e);
    return new ProblemException(
        ProblemCode.BLOB_STORE_UNAVAILABLE, "The blob store is unavailable. Try again later.");
  }

  /**
   * Logs {@code blob_store.unavailable}: at {@code ERROR} for a configuration problem, otherwise at
   * {@code WARN}. The cause never contains a credential.
   *
   * @param e the failure
   */
  static void logUnavailable(BlobStoreUnavailableException e) {
    (e.configurationProblem() ? LOG.atError() : LOG.atWarn())
        .setMessage("blob_store.unavailable")
        .addKeyValue("error", e.getClass().getName())
        .addKeyValue("cause", String.valueOf(e.getMessage()))
        .log();
  }

  // --- GET /v1/artifacts/resolve ---

  private void resolve(Context ctx) {
    QueryParameters query = QueryParameters.parse(ctx.queryString());
    String id = requiredId(query);
    String hex = single(query, "digest", ProblemCode.INVALID_DIGEST);
    if (hex == null) {
      throw new ProblemException(ProblemCode.MISSING_PARAMETER, "The parameter digest is missing.");
    }
    Sha256 digest =
        Sha256.parse(hex)
            .orElseThrow(() ->
                new ProblemException(
                    ProblemCode.INVALID_DIGEST,
                    "digest must be 64 lowercase hexadecimal characters."));
    if (!store.isHeldUnder(id, digest)) {
      // PROJ-12: a deleted digest answers 410 under any id
      refuseIfDeleted(digest);
      throw new ProblemException(
          ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this id with this digest.");
    }
    ctx.status(308);
    ctx.header("Location", urls.artifactBytes(digest.hex()));
    ctx.header("Cache-Control", IMMUTABLE);
  }

  // --- GET /v1/artifacts/sha256/{hex} ---

  private void metadata(Context ctx) {
    json(ctx, metadataBody(findOr404(pathDigest(ctx))));
  }

  /**
   * The metadata JSON of a digest, as answered by {@code GET /v1/artifacts/sha256/{hex}}.
   *
   * @param artifact the artifact
   * @return the body
   */
  ObjectNode metadataBody(Artifact artifact) {
    List<String> ids = store.ids(artifact.digest(), MAX_IDS + 1);
    ObjectNode body = JSON.createObjectNode();
    body.set("digest", digest(artifact.digest()));
    body.put("size", artifact.size());
    body.put("mediaType", artifact.mediaType());
    body.put("artifactType", artifact.type().specName());
    body.put("storedAt", DateTimeFormatter.ISO_INSTANT.format(artifact.storedAt()));
    ArrayNode idArray = body.putArray("ids");
    ids.stream().limit(MAX_IDS).forEach(idArray::add);
    body.put("idsTruncated", ids.size() > MAX_IDS);
    body.put("href", urls.artifactBytes(artifact.digest().hex()));
    store.publisherLabel(artifact.digest()).ifPresent(label -> body.put("publisherLabel", label));
    store
        .withdrawnAt(artifact.digest())
        .ifPresent(at -> body.put("withdrawnAt", DateTimeFormatter.ISO_INSTANT.format(at)));
    ReportRecords records = reports;
    if (records != null && artifact.type() == ArtifactType.REPORT) {
      records.find(artifact.digest()).ifPresent(report -> body.set("report", report(report)));
    }
    store
        .summary(artifact.digest())
        .ifPresent(summary -> body.set(summaryName(summary), summary(summary)));
    return body;
  }

  private static ObjectNode report(ReportInfo report) {
    ObjectNode node = JSON.createObjectNode();
    node.put("id", report.id());
    node.put("issuer", report.issuer());
    node.put("kid", report.kid());
    node.put("equivocation", report.equivocation());
    return node;
  }

  private static String summaryName(DocumentSummary summary) {
    return summary.type() == ArtifactType.DEFINITION ? "definition" : "profile";
  }

  /** The {@code definition} or {@code profile} object of the metadata (PROJ-6). */
  private static ObjectNode summary(DocumentSummary summary) {
    ObjectNode node = JSON.createObjectNode();
    node.put("id", summary.id());
    node.put("version", summary.version());
    node.put("name", summary.name());
    String kind = summary.kind();
    if (kind != null) {
      node.put("kind", kind);
    }
    String purposeId = summary.purposeId();
    if (purposeId != null) {
      node.putObject("purpose").put("id", purposeId);
    }
    return node;
  }

  // --- GET /v1/artifacts?id= ---

  private void versions(Context ctx) {
    QueryParameters query = QueryParameters.parse(ctx.queryString());
    String id = requiredId(query);
    int limit = limit(query);
    String cursor = single(query, "cursor", ProblemCode.INVALID_CURSOR);
    if (cursor != null && cursor.isEmpty()) {
      throw new ProblemException(ProblemCode.INVALID_CURSOR, "The cursor is invalid.");
    }
    VersionsPage page;
    try {
      page = store.versions(id, cursor, limit);
    } catch (InvalidCursorException e) {
      throw new ProblemException(
          ProblemCode.INVALID_CURSOR, "The cursor is malformed or belongs to another id.");
    }
    ObjectNode body = JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    for (ArtifactRef ref : page.refs()) {
      items.add(ref(ref));
    }
    String next = page.next();
    if (next != null) {
      String url =
          urls.url(
              "/v1/artifacts?id="
                  + PublicUrls.encode(id)
                  + "&limit="
                  + limit
                  + "&cursor="
                  + PublicUrls.encode(next));
      body.put("next", url);
      ctx.header("Link", "<" + url + ">; rel=\"next\"");
    }
    json(ctx, body);
  }

  private ObjectNode ref(ArtifactRef ref) {
    Artifact artifact = ref.artifact();
    ObjectNode node = JSON.createObjectNode();
    node.put("id", ref.id());
    node.set("digest", digest(artifact.digest()));
    node.put("mediaType", artifact.mediaType());
    node.put("size", artifact.size());
    node.put("artifactType", artifact.type().specName());
    node.put("storedAt", DateTimeFormatter.ISO_INSTANT.format(artifact.storedAt()));
    node.put("href", urls.artifactBytes(artifact.digest().hex()));
    String label = ref.publisherLabel();
    if (label != null) {
      node.put("publisherLabel", label);
    }
    String version = ref.version();
    if (version != null) {
      node.put("version", version);
    }
    Instant withdrawnAt = ref.withdrawnAt();
    if (withdrawnAt != null) {
      node.put("withdrawnAt", DateTimeFormatter.ISO_INSTANT.format(withdrawnAt));
    }
    return node;
  }

  // --- helpers ---

  private static ObjectNode digest(Sha256 digest) {
    ObjectNode node = JSON.createObjectNode();
    node.put("algorithm", Sha256.ALGORITHM);
    node.put("value", digest.hex());
    return node;
  }

  private static void json(Context ctx, ObjectNode body) {
    ctx.status(200).contentType(JSON_TYPE).result(JSON.writeValueAsBytes(body));
  }

  private static Sha256 pathDigest(Context ctx) {
    return Sha256.parse(ctx.pathParam("hex"))
        .orElseThrow(() ->
            new ProblemException(
                ProblemCode.INVALID_DIGEST,
                "The digest must be 64 lowercase hexadecimal characters."));
  }

  private Artifact findOr404(Sha256 digest) {
    Optional<Artifact> found = store.find(digest);
    if (found.isPresent()) {
      return found.get();
    }
    refuseIfDeleted(digest);
    throw new ProblemException(
        ProblemCode.ARTIFACT_NOT_FOUND, "The catalogue does not hold this digest.");
  }

  /** PROJ-12 AC-15: {@code 410 ARTIFACT_DELETED} for a digest with a tombstone. */
  private void refuseIfDeleted(Sha256 digest) {
    Optional<Tombstone> tombstone = store.tombstone(digest);
    if (tombstone.isPresent()) {
      throw Problems.deleted(tombstone.get(), 410);
    }
  }

  private static String requiredId(QueryParameters query) {
    String id = single(query, "id", ProblemCode.INVALID_ARTIFACT_ID);
    if (id == null) {
      throw new ProblemException(ProblemCode.MISSING_PARAMETER, "The parameter id is missing.");
    }
    if (!ArtifactIds.isValid(id)) {
      throw new ProblemException(
          ProblemCode.INVALID_ARTIFACT_ID,
          "id must be an absolute URI of at most " + ArtifactIds.MAX_LENGTH + " characters.");
    }
    return id;
  }

  /**
   * The {@code limit} parameter: absent gives {@link #DEFAULT_LIMIT}.
   *
   * @param query the parameters
   * @return 1 to {@link ArtifactStore#MAX_PAGE_SIZE}
   * @throws ProblemException {@code INVALID_LIMIT} otherwise
   */
  public static int limit(QueryParameters query) {
    String limit = single(query, "limit", ProblemCode.INVALID_LIMIT);
    if (limit == null) {
      return DEFAULT_LIMIT;
    }
    if (!limit.matches("[0-9]{1,4}")) {
      throw invalidLimit();
    }
    int value = Integer.parseInt(limit);
    if (value < 1 || value > ArtifactStore.MAX_PAGE_SIZE) {
      throw invalidLimit();
    }
    return value;
  }

  private static ProblemException invalidLimit() {
    return new ProblemException(
        ProblemCode.INVALID_LIMIT,
        "limit must be an integer from 1 to " + ArtifactStore.MAX_PAGE_SIZE + ".");
  }

  /**
   * The single value of a parameter, null if absent; a repeated or undecodable value is invalid.
   *
   * @param query the parameters
   * @param name the parameter name
   * @param invalid the problem code of a repeated or undecodable value
   * @return the value or null
   */
  public static @Nullable String single(QueryParameters query, String name, ProblemCode invalid) {
    List<@Nullable String> values = query.all(name);
    if (values.isEmpty()) {
      return null;
    }
    String value = values.get(0);
    if (values.size() > 1 || value == null) {
      throw new ProblemException(invalid, "The parameter " + name + " is invalid or repeated.");
    }
    return value;
  }
}
