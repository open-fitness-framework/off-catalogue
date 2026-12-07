package org.openfitnessframework.off.catalogue.db;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.sql.SQLException;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;

/**
 * Creates every {@link Jdbi} of the catalogue, with the statement timer of PROJ-13: each statement
 * is counted in {@code ofc_db_query_duration_seconds} under a name from a fixed set.
 */
public final class Jdbis {

  /**
   * Statement attribute naming a query built at run time (e.g. a search), set with {@code
   * define(QUERY_ATTRIBUTE, "<name>")}.
   */
  public static final String QUERY_ATTRIBUTE = "ofcQuery";

  /** Name of a statement that is neither a query constant nor named. */
  public static final String OTHER = "other";

  private static final Map<String, String> NAMES =
      names(
          "store.ArtifactQueries",
          "index.IndexQueries",
          "issuer.IssuerQueries",
          "ownership.OwnershipQueries",
          "ingest.ReportQueries",
          "search.SearchQueries");

  private static final SqlLogger TIMER =
      new SqlLogger() {
        @Override
        public void logAfterExecution(StatementContext context) {
          record(context);
        }

        @Override
        public void logException(StatementContext context, SQLException ex) {
          record(context);
        }
      };

  private Jdbis() {}

  /**
   * Creates a {@link Jdbi} on the pool with the statement timer.
   *
   * @param dataSource the pool
   * @return the Jdbi
   */
  public static Jdbi create(DataSource dataSource) {
    Jdbi jdbi = Jdbi.create(dataSource);
    jdbi.setSqlLogger(TIMER);
    return jdbi;
  }

  /**
   * The query name of a statement: its {@link #QUERY_ATTRIBUTE}, the name of its query constant
   * (e.g. {@code ArtifactQueries.FIND_BY_DIGEST}) or {@link #OTHER}.
   *
   * @param context the statement
   * @return the name, from a fixed set
   */
  static String name(StatementContext context) {
    if (context.getAttribute(QUERY_ATTRIBUTE) instanceof String named) {
      return named;
    }
    @Nullable String raw = context.getRawSql();
    String constant = raw == null ? null : NAMES.get(raw);
    return constant == null ? OTHER : constant;
  }

  private static void record(StatementContext context) {
    long nanos = context.getElapsedTime(ChronoUnit.NANOS);
    if (nanos >= 0) {
      CatalogueMetrics.DB_QUERY_DURATION.labelValues(name(context)).observe(nanos / 1e9);
    }
  }

  /** The SQL constants of the query holders (package-private, hence by name) → their names. */
  private static Map<String, String> names(String... holders) {
    Map<String, String> names = new HashMap<>();
    for (String holderName : holders) {
      Class<?> holder;
      try {
        holder = Class.forName("org.openfitnessframework.off.catalogue." + holderName);
      } catch (ClassNotFoundException e) {
        throw new IllegalStateException("query holder missing: " + holderName, e);
      }
      for (Field field : holder.getDeclaredFields()) {
        int modifiers = field.getModifiers();
        if (field.getType() == String.class
            && Modifier.isStatic(modifiers)
            && Modifier.isFinal(modifiers)) {
          try {
            field.setAccessible(true);
            if (field.get(null) instanceof String sql) {
              names.putIfAbsent(sql, holder.getSimpleName() + "." + field.getName());
            }
          } catch (IllegalAccessException | RuntimeException e) {
            // A constant that cannot be read is simply not named
          }
        }
      }
    }
    return Map.copyOf(names);
  }
}
