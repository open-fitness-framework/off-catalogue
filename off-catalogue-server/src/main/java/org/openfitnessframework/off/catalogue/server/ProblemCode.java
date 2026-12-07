package org.openfitnessframework.off.catalogue.server;

/** The stable problem codes of the HTTP API, documented in {@code openapi.yaml}. */
public enum ProblemCode {
  /** A digest that is not exactly 64 lowercase hexadecimal characters. */
  INVALID_DIGEST(400),
  /** An id that is not an absolute URI of at most 2048 characters, or given twice. */
  INVALID_ARTIFACT_ID(400),
  /** A required query parameter is missing. */
  MISSING_PARAMETER(400),
  /** A {@code limit} that is not an integer from 1 to 1000. */
  INVALID_LIMIT(400),
  /** A cursor that is malformed or belongs to another id. */
  INVALID_CURSOR(400),
  /** An {@code artifactType} given twice or not one of the nine artifact types. */
  INVALID_ARTIFACT_TYPE(400),
  /** An {@code id} given for evidence, which is held by digest only. */
  ID_NOT_ALLOWED(400),
  /**
   * An {@code issuer} filter that is empty, repeated, longer than 2048 characters or not an
   * absolute URI.
   */
  INVALID_ISSUER(400),
  /** A {@code prefix} filter that is empty, repeated or longer than 2048 characters. */
  INVALID_PREFIX(400),
  /** {@code issuer} and {@code prefix} given together. */
  CONFLICTING_FILTERS(400),
  /**
   * A search filter ({@code assetId}, {@code representationId}, {@code snapshotId}, {@code
   * purpose}) that is empty, repeated or longer than 2048 characters.
   */
  INVALID_FILTER(400),
  /** A {@code digestKind} other than {@code content} or {@code manifest}, or given twice. */
  INVALID_DIGEST_KIND(400),
  /** A {@code parameters} filter that is not a JSON object, or given twice. */
  INVALID_PARAMETERS(400),
  /** A {@code withdrawn} other than {@code exclude} or {@code include}, or given twice. */
  INVALID_WITHDRAWN(400),
  /** A report search body that breaks the rules; see {@code violations}. */
  INVALID_SEARCH(400),
  /** A {@code Content-Digest} header that is not a valid RFC 9530 dictionary. */
  INVALID_CONTENT_DIGEST(400),
  /** The upload broke off: client gone, body shorter than announced, or stalled. */
  UPLOAD_INCOMPLETE(400),
  /** A missing, malformed or refused gateway token; never says which check failed. */
  AUTHENTICATION_FAILED(401),
  /** A valid gateway token without the publisher role. */
  PUBLISHER_ROLE_REQUIRED(403),
  /** The id belongs to another publisher. */
  ID_OWNED_BY_ANOTHER_PUBLISHER(403),
  /** The id was stored before ownership existed and has no owner yet. */
  ID_WITHOUT_OWNER(403),
  /**
   * Only the publisher who first stored a report or evidence, or the owner of every id of another
   * artifact, may withdraw or reinstate it.
   */
  WITHDRAWAL_NOT_PERMITTED(403),
  /** The catalogue does not hold the artifact (or the id + digest pair). */
  ARTIFACT_NOT_FOUND(404),
  /** The catalogue holds no profile with the given id and digest. */
  PROFILE_NOT_FOUND(404),
  /** The issuer directory does not list the issuer (the issuer page of PROJ-15). */
  ISSUER_NOT_FOUND(404),
  /**
   * The digest was deleted for a legal reason: {@code 410} when reading, {@code 409} when its bytes
   * are stored again; with {@code deletedAt} and {@code reason}.
   */
  ARTIFACT_DELETED(410),
  /** The id already holds digests of another artifact type. */
  CONFLICTING_ID_TYPE(409),
  /** The digest is already held with another artifact type or media type. */
  CONFLICTING_DIGEST(409),
  /** The id + version of the profile or definition is already held with other bytes. */
  VERSION_TAKEN(409),
  /** The body is larger than the size limit of its artifact type. */
  UPLOAD_TOO_LARGE(413),
  /** A {@code Content-Type} that is missing, malformed or not on the list of its type. */
  UNSUPPORTED_MEDIA_TYPE(415),
  /** HTML, XHTML, SVG or JavaScript: active content is never accepted. */
  ACTIVE_CONTENT_NOT_ACCEPTED(415),
  /** A {@code Content-Encoding} other than {@code identity}. */
  UNSUPPORTED_CONTENT_ENCODING(415),
  /** {@code report}, {@code profile} and {@code definition} are not uploaded here. */
  ARTIFACT_TYPE_NOT_ACCEPTED(422),
  /** The bytes do not match the {@code sha-256} member of {@code Content-Digest}. */
  DIGEST_MISMATCH(422),
  /** off-core's {@code ReportVerifier} refused the report; its violations are in the problem. */
  REPORT_REJECTED(422),
  /** The report issuer publishes no usable JWKS at its issuer URI. */
  ISSUER_JWKS_UNUSABLE(422),
  /** The credential {@code id} is longer than 2048 characters or not a storable artifact id. */
  REPORT_ID_NOT_ACCEPTED(422),
  /** off-core refuses the assertion definition; see {@code violations}. */
  INVALID_DEFINITION(422),
  /** off-core refuses the profile (structure or requirements); see {@code violations}. */
  INVALID_PROFILE(422),
  /** A requirement pins a definition the catalogue does not hold with that id and digest. */
  UNRESOLVED_DEFINITION(422),
  /** A requirement of a new profile pins a definition its publisher has withdrawn. */
  DEFINITION_WITHDRAWN(422),
  /** A profile or definition {@code version} longer than 255 characters. */
  VERSION_TOO_LONG(422),
  /** A profile or definition {@code id} longer than 2048 characters or not RFC 3986. */
  ID_NOT_ACCEPTED(422),
  /** The blob store cannot be used right now; retry later. */
  BLOB_STORE_UNAVAILABLE(503, true),
  /** No gateway is configured: authenticated endpoints (writes) are switched off. */
  GATEWAY_NOT_CONFIGURED(503),
  /** No usable copy of the gateway JWKS; retry later. */
  GATEWAY_JWKS_UNAVAILABLE(503, true),
  /** The report issuer's JWKS cannot be fetched right now (timeout, connection, 5xx, 429). */
  ISSUER_JWKS_UNAVAILABLE(503, true),
  /** All upload slots are in use; retry later. */
  TOO_MANY_UPLOADS(503, true),
  /** The temporary directory for uploads cannot be used (e.g. full); retry later. */
  TEMPORARY_STORAGE_UNAVAILABLE(503, true),
  /** The artifact is recorded, but its bytes are missing from the blob store. */
  ARTIFACT_BYTES_MISSING(500),
  /** An unexpected error. */
  INTERNAL_ERROR(500);

  private final int status;
  private final boolean retryable;

  ProblemCode(int status) {
    this(status, false);
  }

  ProblemCode(int status, boolean retryable) {
    this.status = status;
    this.retryable = retryable;
  }

  /**
   * Whether the client should retry later; the response then carries {@code Retry-After}.
   *
   * @return true for temporary conditions
   */
  public boolean retryable() {
    return retryable;
  }

  /**
   * The HTTP status of the problem.
   *
   * @return e.g. 404
   */
  public int status() {
    return status;
  }
}
