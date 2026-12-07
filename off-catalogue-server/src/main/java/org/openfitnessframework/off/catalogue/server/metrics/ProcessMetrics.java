package org.openfitnessframework.off.catalogue.server.metrics;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.prometheus.metrics.core.metrics.GaugeWithCallback;
import io.prometheus.metrics.core.metrics.Info;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.server.BuildInfo;

/**
 * The metrics that describe the process rather than events: the standard JVM and process metrics
 * (including resident memory), {@code ofc_db_pool_connections} and {@code ofc_build_info}.
 * Registered once per process, when metrics are switched on.
 */
public final class ProcessMetrics {

  private static final AtomicBoolean REGISTERED = new AtomicBoolean();

  private static final AtomicReference<@Nullable HikariDataSource> POOL = new AtomicReference<>();

  private static final AtomicReference<BuildInfo> BUILD =
      new AtomicReference<>(new BuildInfo("unknown", BuildInfo.UNKNOWN_COMMIT));

  private static final Info BUILD_INFO =
      Info.builder()
          .name("ofc_build_info")
          .help("Version and commit of the running OFC; the value is always 1")
          .labelNames("version", "commit")
          .build();

  private ProcessMetrics() {}

  /**
   * Registers the process metrics (once) and points them at this pool and build.
   *
   * @param pool the connection pool of the running server
   * @param build version and commit
   */
  public static void register(HikariDataSource pool, BuildInfo build) {
    POOL.set(pool);
    BuildInfo previous = BUILD.getAndSet(build);
    BUILD_INFO.remove(previous.version(), previous.commit());
    BUILD_INFO.setLabelValues(build.version(), build.commit());
    if (!REGISTERED.compareAndSet(false, true)) {
      return;
    }
    JvmMetrics.builder().register(CatalogueMetrics.REGISTRY);
    CatalogueMetrics.REGISTRY.register(BUILD_INFO);
    GaugeWithCallback.builder()
        .name("ofc_db_pool_connections")
        .help("Connections of the database pool, by state (active, idle, pending)")
        .labelNames("state")
        .callback(callback -> {
          HikariDataSource current = POOL.get();
          HikariPoolMXBean bean = current == null ? null : current.getHikariPoolMXBean();
          if (bean != null) {
            callback.call(bean.getActiveConnections(), "active");
            callback.call(bean.getIdleConnections(), "idle");
            callback.call(bean.getThreadsAwaitingConnection(), "pending");
          }
        })
        .register(CatalogueMetrics.REGISTRY);
  }

  /**
   * Stops reading the pool, e.g. when it is closed.
   *
   * @param pool the pool that is closed
   */
  public static void release(HikariDataSource pool) {
    POOL.compareAndSet(pool, null);
  }
}
