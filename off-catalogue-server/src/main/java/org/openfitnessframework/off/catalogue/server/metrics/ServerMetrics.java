package org.openfitnessframework.off.catalogue.server.metrics;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.core.metrics.Histogram;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.server.ProblemCode;

/**
 * The metrics the server counts, in the registry of {@link CatalogueMetrics}. Label values only
 * from fixed sets: route templates, methods, statuses, problem codes, artifact types and results.
 */
public final class ServerMetrics {

  /** Result of a write that was refused with a problem. */
  public static final String REJECTED = "rejected";

  /** Label value of a missing problem code. */
  public static final String NO_CODE = "";

  /** Label value of an artifact type not known yet when the upload was refused. */
  public static final String UNKNOWN_TYPE = "unknown";

  /** Requests, by route template, method, status and problem code. */
  public static final Counter HTTP_REQUESTS =
      Counter.builder()
          .name("ofc_http_requests_total")
          .help("HTTP requests answered, by route template, method, status and problem code")
          .labelNames("route", "method", "status", "code")
          .register(CatalogueMetrics.REGISTRY);

  /** Request durations, by route template and method. */
  public static final Histogram HTTP_REQUEST_DURATION =
      Histogram.builder()
          .name("ofc_http_request_duration_seconds")
          .help("Duration of HTTP requests, by route template and method")
          .classicOnly()
          .classicUpperBounds(0.005, 0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1, 2, 5, 10, 30, 60)
          .labelNames("route", "method")
          .register(CatalogueMetrics.REGISTRY);

  /** Report ingests, by result ({@code stored}, {@code unchanged}, {@code rejected}) and code. */
  public static final Counter REPORTS_INGESTED =
      Counter.builder()
          .name("ofc_reports_ingested_total")
          .help("Report ingests, by result (stored, unchanged, rejected) and problem code")
          .labelNames("result", "code")
          .register(CatalogueMetrics.REGISTRY);

  /** Publications, by artifact type ({@code profile}, {@code definition}), result and code. */
  public static final Counter PUBLICATIONS =
      Counter.builder()
          .name("ofc_publications_total")
          .help(
              "Profile and definition publications, by artifact type, result (stored, unchanged,"
                  + " rejected) and problem code")
          .labelNames("artifact_type", "result", "code")
          .register(CatalogueMetrics.REGISTRY);

  /** Uploads, by artifact type, result and code. */
  public static final Counter UPLOADS =
      Counter.builder()
          .name("ofc_uploads_total")
          .help(
              "Uploads, by artifact type, result (stored, id_added, unchanged, rejected) and"
                  + " problem code")
          .labelNames("artifact_type", "result", "code")
          .register(CatalogueMetrics.REGISTRY);

  /** Bytes received in uploads, by artifact type. */
  public static final Counter UPLOAD_BYTES =
      Counter.builder()
          .name("ofc_upload_bytes_total")
          .help("Bytes received in uploads, by artifact type")
          .labelNames("artifact_type")
          .register(CatalogueMetrics.REGISTRY);

  /** Uploads in progress. */
  public static final Gauge UPLOADS_IN_PROGRESS =
      Gauge.builder()
          .name("ofc_uploads_in_progress")
          .help("Uploads in progress")
          .register(CatalogueMetrics.REGISTRY);

  private ServerMetrics() {}

  /**
   * The label value of a problem code.
   *
   * @param code the code, or null
   * @return its name, or {@link #NO_CODE}
   */
  public static String code(@Nullable ProblemCode code) {
    return code == null ? NO_CODE : code.name();
  }
}
