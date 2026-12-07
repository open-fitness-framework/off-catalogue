package org.openfitnessframework.off.catalogue.ingest;

import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.fetch.IssuerJwksFetcher;
import org.openfitnessframework.off.catalogue.jwks.InvalidJwksException;
import org.openfitnessframework.off.catalogue.jwks.JwkSet;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The issuer JWKS cache (PROJ-7 AC-10): per issuer, the EC P-256 public keys of its JWKS by {@code
 * kid}, used for {@link Settings#ttl()} after the fetch. A {@code kid} that is not in the cached
 * keys causes one refetch; an issuer is fetched at most once per {@link
 * Settings#minFetchInterval()}, and within that time the last result applies (its failure, or the
 * keys it brought). At most {@link Settings#maxIssuers()} issuers; the least recently used one is
 * dropped. Only parsed public keys are kept. Thread-safe: lookups of one issuer wait for one fetch,
 * different issuers fetch in parallel.
 */
public final class IssuerKeys {

  private static final Logger LOG = LoggerFactory.getLogger(IssuerKeys.class);

  /**
   * The longest issuer URI fetched (the length limit of artifact ids). A longer one publishes no
   * usable JWKS: it is neither fetched nor cached, so that 1,000 cache entries stay small.
   */
  public static final int MAX_ISSUER_LENGTH = 2048;

  /** Fetches the document at an issuer URI. */
  @FunctionalInterface
  public interface Source {
    /**
     * Fetches the document.
     *
     * @param issuer the issuer URI, exactly as in the credential
     * @return the bytes of the answer
     * @throws FetchException if the fetch fails or is refused
     */
    byte[] fetch(String issuer) throws FetchException;
  }

  /**
   * Limits of the cache.
   *
   * @param ttl how long fetched keys are used
   * @param maxIssuers the most issuers held
   * @param minFetchInterval the least time between two fetches of one issuer
   */
  public record Settings(Duration ttl, int maxIssuers, Duration minFetchInterval) {

    /** 10 minutes, 1,000 issuers, 30 seconds (PROJ-7 AC-10). */
    public static final Settings DEFAULTS =
        new Settings(Duration.ofMinutes(10), 1000, Duration.ofSeconds(30));

    /** Validates. */
    public Settings {
      Objects.requireNonNull(ttl, "ttl");
      Objects.requireNonNull(minFetchInterval, "minFetchInterval");
      if (maxIssuers < 1) {
        throw new IllegalArgumentException("maxIssuers must be positive");
      }
    }
  }

  /** The outcome of a lookup. */
  public enum Status {
    /** The issuer publishes an EC P-256 key with the {@code kid}. */
    FOUND,
    /** The issuer's JWKS has no EC P-256 key with the {@code kid}. */
    UNKNOWN_KID,
    /** The issuer publishes no usable JWKS (permanent). */
    UNUSABLE,
    /** The issuer's JWKS could not be fetched right now (temporary). */
    UNAVAILABLE
  }

  /**
   * A lookup.
   *
   * @param status what was found
   * @param key the key when {@link Status#FOUND}
   * @param cause short English cause of a failed fetch, safe to log
   */
  public record Lookup(Status status, @Nullable P256PublicKey key, @Nullable String cause) {}

  private record Failure(boolean temporary, String cause) {}

  /** The state of one issuer; guarded by its lock. */
  private static final class Cached {
    final ReentrantLock lock = new ReentrantLock();
    @Nullable Map<String, P256PublicKey> keys;
    @Nullable Instant keysFetchedAt;
    @Nullable Instant lastFetchAt;
    @Nullable Failure lastFailure;
  }

  private final Source source;
  private final Clock clock;
  private final Settings settings;
  private final ReentrantLock mapLock = new ReentrantLock();
  private final LinkedHashMap<String, Cached> entries;

  /**
   * Creates the cache.
   *
   * @param source fetches issuer URIs
   * @param clock the clock for ages and intervals
   * @param settings the limits
   */
  public IssuerKeys(Source source, Clock clock, Settings settings) {
    this.source = Objects.requireNonNull(source, "source");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.settings = Objects.requireNonNull(settings, "settings");
    int max = settings.maxIssuers();
    this.entries =
        new LinkedHashMap<>(16, 0.75f, true) {
          private static final long serialVersionUID = 1L;

          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > max;
          }
        };
  }

  /**
   * Finds the EC P-256 key of an issuer by {@code kid}.
   *
   * @param issuer the issuer URI, exactly as in the credential
   * @param kid the {@code kid} of the protected header, compared exactly
   * @return the key, or why there is none
   */
  public Lookup find(String issuer, String kid) {
    if (issuer.length() > MAX_ISSUER_LENGTH) {
      return new Lookup(Status.UNUSABLE, null, "issuer URI longer than 2048 characters");
    }
    Cached entry = entry(issuer);
    entry.lock.lock();
    try {
      Instant now = clock.instant();
      P256PublicKey cached = freshKey(entry, kid, now);
      if (cached != null) {
        CatalogueMetrics.ISSUER_JWKS_CACHE_REQUESTS.labelValues("hit").inc();
        return new Lookup(Status.FOUND, cached, null);
      }
      CatalogueMetrics.ISSUER_JWKS_CACHE_REQUESTS.labelValues("miss").inc();
      Instant last = entry.lastFetchAt;
      if (last == null || Duration.between(last, now).compareTo(settings.minFetchInterval()) >= 0) {
        fetch(entry, issuer, now);
      }
      Failure failure = entry.lastFailure;
      if (failure != null) {
        return new Lookup(
            failure.temporary() ? Status.UNAVAILABLE : Status.UNUSABLE, null, failure.cause());
      }
      P256PublicKey key = freshKey(entry, kid, now);
      return key == null
          ? new Lookup(Status.UNKNOWN_KID, null, null)
          : new Lookup(Status.FOUND, key, null);
    } finally {
      entry.lock.unlock();
    }
  }

  /**
   * The number of issuers held.
   *
   * @return at most {@link Settings#maxIssuers()}
   */
  public int size() {
    mapLock.lock();
    try {
      return entries.size();
    } finally {
      mapLock.unlock();
    }
  }

  private Cached entry(String issuer) {
    mapLock.lock();
    try {
      Cached entry = entries.computeIfAbsent(issuer, unused -> new Cached());
      CatalogueMetrics.ISSUER_JWKS_CACHE_ENTRIES.set(entries.size());
      return entry;
    } finally {
      mapLock.unlock();
    }
  }

  private @Nullable P256PublicKey freshKey(Cached entry, String kid, Instant now) {
    Map<String, P256PublicKey> keys = entry.keys;
    Instant fetchedAt = entry.keysFetchedAt;
    if (keys == null
        || fetchedAt == null
        || Duration.between(fetchedAt, now).compareTo(settings.ttl()) >= 0) {
      return null;
    }
    return keys.get(kid);
  }

  private void fetch(Cached entry, String issuer, Instant now) {
    entry.lastFetchAt = now;
    String description = IssuerJwksFetcher.describe(issuer);
    try {
      JwkSet set = JwkSet.parse(source.fetch(issuer), true);
      Map<String, P256PublicKey> keys = new HashMap<>();
      for (JwkSet.Key key : set.keys()) {
        if (key.alg().equals(JwkSet.ES256) && key.key() instanceof ECPublicKey ec) {
          keys.put(key.kid(), P256PublicKey.of(ec));
        }
      }
      entry.keys = Map.copyOf(keys);
      entry.keysFetchedAt = now;
      entry.lastFailure = null;
      CatalogueMetrics.JWKS_FETCHES.labelValues("issuer", CatalogueMetrics.SUCCESS).inc();
      LOG.atInfo()
          .setMessage("jwks.fetched")
          .addKeyValue("issuer", description)
          .addKeyValue("keys", keys.size())
          .log();
    } catch (FetchException e) {
      failed(entry, description, new Failure(e.isTemporary(), String.valueOf(e.getMessage())));
    } catch (InvalidJwksException e) {
      failed(
          entry, description, new Failure(false, "not a JWKS: " + String.valueOf(e.getMessage())));
    } catch (IllegalArgumentException e) {
      failed(entry, description, new Failure(false, "not a JWKS: invalid P-256 key"));
    }
  }

  private static void failed(Cached entry, String description, Failure failure) {
    entry.lastFailure = failure;
    CatalogueMetrics.JWKS_FETCHES.labelValues("issuer", CatalogueMetrics.FAILURE).inc();
    LOG.atWarn()
        .setMessage("jwks.fetch_failed")
        .addKeyValue("issuer", description)
        .addKeyValue("temporary", failure.temporary())
        .addKeyValue("cause", failure.cause())
        .log();
  }
}
