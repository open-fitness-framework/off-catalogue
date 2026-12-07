package org.openfitnessframework.off.catalogue.metrics;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

/**
 * The process-wide metrics registry and the metrics of the core. Every label value comes from a
 * fixed set in the code: artifact types, results, operations and query names; never an id, digest,
 * {@code sub}, URL, host or issuer.
 */
public final class CatalogueMetrics {

  /** The registry served at {@code /metrics} when metrics are on. */
  public static final PrometheusRegistry REGISTRY = new PrometheusRegistry();

  /** Result label of a successful operation. */
  public static final String SUCCESS = "success";

  /** Result label of a failed operation. */
  public static final String FAILURE = "failure";

  /** Artifacts newly stored, by artifact type. */
  public static final Counter ARTIFACTS_STORED =
      Counter.builder()
          .name("ofc_artifacts_stored_total")
          .help("Artifacts newly stored (new digests), by artifact type")
          .labelNames("artifact_type")
          .register(REGISTRY);

  /** Operations on the blob store, by operation and result. */
  public static final Counter BLOB_STORE_OPERATIONS =
      Counter.builder()
          .name("ofc_blob_store_operations_total")
          .help("Operations on the blob store, by operation (put, open, exists, check) and result")
          .labelNames("operation", "result")
          .register(REGISTRY);

  /** Reports whose id and version name another digest. */
  public static final Counter REPORT_EQUIVOCATIONS =
      Counter.builder()
          .name("ofc_report_equivocations_total")
          .help("Reports stored whose id and version already name other report bytes")
          .register(REGISTRY);

  /** JWKS fetches, by kind ({@code gateway}, {@code issuer}) and result. */
  public static final Counter JWKS_FETCHES =
      Counter.builder()
          .name("ofc_jwks_fetches_total")
          .help("JWKS fetches, by kind (gateway, issuer) and result (success, failure)")
          .labelNames("kind", "result")
          .register(REGISTRY);

  /** Look-ups in the issuer JWKS cache, by result ({@code hit}, {@code miss}). */
  public static final Counter ISSUER_JWKS_CACHE_REQUESTS =
      Counter.builder()
          .name("ofc_issuer_jwks_cache_requests_total")
          .help("Look-ups of an issuer key in the issuer JWKS cache, by result (hit, miss)")
          .labelNames("result")
          .register(REGISTRY);

  /** Issuers held in the issuer JWKS cache. */
  public static final Gauge ISSUER_JWKS_CACHE_ENTRIES =
      Gauge.builder()
          .name("ofc_issuer_jwks_cache_entries")
          .help("Issuers held in the issuer JWKS cache")
          .register(REGISTRY);

  /** Duration of database statements, by query name. */
  public static final Histogram DB_QUERY_DURATION =
      Histogram.builder()
          .name("ofc_db_query_duration_seconds")
          .help("Duration of database statements, by query name from a fixed set")
          .classicOnly()
          .classicUpperBounds(0.001, 0.005, 0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1, 2, 5)
          .labelNames("query")
          .register(REGISTRY);

  private CatalogueMetrics() {}
}
