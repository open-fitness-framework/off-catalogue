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
  /** The catalogue does not hold the artifact (or the id + digest pair). */
  ARTIFACT_NOT_FOUND(404),
  /** The blob store cannot be used right now; retry later. */
  BLOB_STORE_UNAVAILABLE(503),
  /** The artifact is recorded, but its bytes are missing from the blob store. */
  ARTIFACT_BYTES_MISSING(500),
  /** An unexpected error. */
  INTERNAL_ERROR(500);

  private final int status;

  ProblemCode(int status) {
    this.status = status;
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
