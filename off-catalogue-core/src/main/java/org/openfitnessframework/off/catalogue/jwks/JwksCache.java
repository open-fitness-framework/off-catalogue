package org.openfitnessframework.off.catalogue.jwks;

import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The last good copy of one JWKS. Fetched in the background (the start never waits), refetched
 * every {@link Settings#refreshInterval()} (after {@link Settings#retryInterval()} when a fetch
 * failed). An unknown {@code kid} triggers one refetch on demand, at most one every {@link
 * Settings#onDemandInterval()} for all callers together; the caller waits for it. Without a usable
 * copy, a lookup tries one refetch under its own limit of the same interval. A copy older than
 * {@link Settings#maxAge()} is not used.
 */
public final class JwksCache implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(JwksCache.class);

  /** Fetches the JWKS document. */
  @FunctionalInterface
  public interface Source {
    /**
     * Fetches the document.
     *
     * @return its bytes
     * @throws FetchException if the fetch fails or is refused
     */
    byte[] fetch() throws FetchException;
  }

  /**
   * Timing of the cache.
   *
   * @param maxAge how long a copy may be used after it was fetched
   * @param refreshInterval time between background fetches after a success
   * @param retryInterval time before the next background fetch after a failure
   * @param onDemandInterval least time between two on-demand refetches
   */
  public record Settings(
      Duration maxAge,
      Duration refreshInterval,
      Duration retryInterval,
      Duration onDemandInterval) {

    /** Default max age: 1 hour. */
    public static final Duration DEFAULT_MAX_AGE = Duration.ofHours(1);

    /**
     * The defaults of the gateway JWKS with a max age.
     *
     * @param maxAge how long a copy may be used
     * @return 5 minutes refresh, 30 seconds retry and on-demand interval
     */
    public static Settings withMaxAge(Duration maxAge) {
      return new Settings(
          maxAge, Duration.ofMinutes(5), Duration.ofSeconds(30), Duration.ofSeconds(30));
    }
  }

  /** The outcome of a key lookup. */
  public enum Status {
    /** Keys with the kid and algorithm were found. */
    FOUND,
    /** A usable copy exists, but it has no key with the kid for the algorithm. */
    UNKNOWN_KID,
    /** No copy younger than the max age. */
    UNAVAILABLE
  }

  /**
   * A key lookup.
   *
   * @param status what was found
   * @param keys the matching keys when {@link Status#FOUND}
   */
  public record Lookup(Status status, List<PublicKey> keys) {
    /** Copies the list. */
    public Lookup {
      keys = List.copyOf(keys);
    }
  }

  private record Copy(JwkSet set, Instant fetchedAt) {}

  private final Source source;
  private final String description;
  private final String eventPrefix;
  private final Clock clock;
  private final Settings settings;
  private final ReentrantLock fetchLock = new ReentrantLock();
  private volatile @Nullable Copy copy;
  private @Nullable Instant lastUnknownKid;
  private @Nullable Instant lastUnavailable;
  private @Nullable ScheduledExecutorService scheduler;

  /**
   * Creates the cache; nothing is fetched until {@link #start()} or a lookup.
   *
   * @param source fetches the document
   * @param description scheme, host and path of the URL, for logs
   * @param eventPrefix prefix of the fetch thread name, e.g. {@code gateway}; the log events are
   *     {@code gateway.jwks_*}
   * @param clock the clock for ages and intervals
   * @param settings timing
   */
  public JwksCache(
      Source source, String description, String eventPrefix, Clock clock, Settings settings) {
    this.source = Objects.requireNonNull(source, "source");
    this.description = Objects.requireNonNull(description, "description");
    this.eventPrefix = Objects.requireNonNull(eventPrefix, "eventPrefix");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  /** Starts the background fetches; the first runs at once on a background thread. */
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService created =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
          Thread thread = new Thread(runnable, "ofc-" + eventPrefix + "-jwks");
          thread.setDaemon(true);
          return thread;
        });
    scheduler = created;
    created.execute(() -> backgroundFetch(created));
  }

  private void backgroundFetch(ScheduledExecutorService on) {
    boolean ok;
    try {
      ok = refresh();
    } catch (RuntimeException e) {
      fetchFailed(e.getClass().getSimpleName());
      ok = false;
    }
    Duration next = ok ? settings.refreshInterval() : settings.retryInterval();
    if (!on.isShutdown()) {
      ScheduledFuture<?> unused =
          on.schedule(() -> backgroundFetch(on), next.toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  /**
   * Fetches the JWKS now and keeps it if it is valid.
   *
   * @return true if a new copy was kept
   */
  public boolean refresh() {
    fetchLock.lock();
    try {
      byte[] document;
      try {
        document = source.fetch();
      } catch (FetchException e) {
        fetchFailed(String.valueOf(e.getMessage()));
        return false;
      }
      JwkSet set;
      try {
        set = JwkSet.parse(document);
      } catch (InvalidJwksException e) {
        LOG.atWarn()
            .setMessage("gateway.jwks_refused")
            .addKeyValue("url", description)
            .addKeyValue("cause", String.valueOf(e.getMessage()))
            .log();
        fetchFailed("invalid JWKS");
        return false;
      }
      copy = new Copy(set, clock.instant());
      CatalogueMetrics.JWKS_FETCHES.labelValues("gateway", CatalogueMetrics.SUCCESS).inc();
      LOG.atInfo()
          .setMessage("gateway.jwks_fetched")
          .addKeyValue("url", description)
          .addKeyValue("keys", set.keys().size())
          .log();
      return true;
    } finally {
      fetchLock.unlock();
    }
  }

  /**
   * Looks up the keys for a token.
   *
   * @param kid the token's key id
   * @param alg {@link JwkSet#ES256} or {@link JwkSet#RS256}
   * @return the keys, or why there are none
   */
  public Lookup find(String kid, String alg) {
    Copy current = usableCopy();
    if (current == null) {
      refetchOnDemand(false);
      current = usableCopy();
      if (current == null) {
        return new Lookup(Status.UNAVAILABLE, List.of());
      }
    }
    List<PublicKey> keys = current.set().find(kid, alg);
    if (keys.isEmpty()) {
      refetchOnDemand(true);
      Copy fresh = usableCopy();
      if (fresh == null) {
        return new Lookup(Status.UNAVAILABLE, List.of());
      }
      keys = fresh.set().find(kid, alg);
    }
    return keys.isEmpty()
        ? new Lookup(Status.UNKNOWN_KID, List.of())
        : new Lookup(Status.FOUND, keys);
  }

  /**
   * Whether a copy younger than the max age exists.
   *
   * @return true if tokens can be checked without a fetch
   */
  public boolean hasUsableCopy() {
    return usableCopy() != null;
  }

  private @Nullable Copy usableCopy() {
    Copy current = copy;
    if (current == null) {
      return null;
    }
    Duration age = Duration.between(current.fetchedAt(), clock.instant());
    return age.compareTo(settings.maxAge()) < 0 ? current : null;
  }

  /**
   * At most one on-demand refetch per interval and trigger (unknown kid, no usable copy);
   * concurrent callers wait for the running one.
   */
  private void refetchOnDemand(boolean unknownKid) {
    fetchLock.lock();
    try {
      Instant now = clock.instant();
      Instant last = unknownKid ? lastUnknownKid : lastUnavailable;
      if (last != null && Duration.between(last, now).compareTo(settings.onDemandInterval()) < 0) {
        return;
      }
      if (unknownKid) {
        lastUnknownKid = now;
      } else {
        lastUnavailable = now;
      }
      refresh();
    } finally {
      fetchLock.unlock();
    }
  }

  /** Stops the background fetches. */
  @Override
  public synchronized void close() {
    ScheduledExecutorService running = scheduler;
    if (running != null) {
      running.shutdownNow();
      scheduler = null;
    }
  }

  private void fetchFailed(String cause) {
    CatalogueMetrics.JWKS_FETCHES.labelValues("gateway", CatalogueMetrics.FAILURE).inc();
    LOG.atWarn()
        .setMessage("gateway.jwks_fetch_failed")
        .addKeyValue("url", description)
        .addKeyValue("cause", cause)
        .log();
  }
}
