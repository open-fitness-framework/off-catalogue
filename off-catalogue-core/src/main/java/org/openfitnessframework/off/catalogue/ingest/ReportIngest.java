package org.openfitnessframework.off.catalogue.ingest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.fetch.IssuerJwksFetcher;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.Artifact;
import org.openfitnessframework.off.catalogue.store.ArtifactIds;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.StoreResult;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.KeyLookup;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ingests one signed report (PROJ-7). Identical bytes that are already held are answered at once;
 * new bytes are checked by off-core's {@link ReportVerifier} with the key the issuer publishes at
 * its issuer URI ({@link IssuerKeys}), then stored exactly as received as artifact type {@code
 * report} under the credential {@code id}, with the report row in the same transaction.
 */
public final class ReportIngest {

  /** The media type of a report: the raw JWS. */
  public static final String MEDIA_TYPE = "application/vc+jwt";

  /** The longest report: 1 MiB. */
  public static final int MAX_BYTES = ArtifactStore.MAX_DATABASE_SIZE;

  private static final Logger LOG = LoggerFactory.getLogger(ReportIngest.class);

  private final ArtifactStore store;
  private final ReportRecords records;
  private final IssuerKeys keys;
  private final Clock clock;

  /**
   * Creates the ingest.
   *
   * @param store the artifact store
   * @param records the report rows
   * @param keys the issuer JWKS cache
   * @param clock the clock for {@code ingestedAt}
   */
  public ReportIngest(ArtifactStore store, ReportRecords records, IssuerKeys keys, Clock clock) {
    this.store = Objects.requireNonNull(store, "store");
    this.records = Objects.requireNonNull(records, "records");
    this.keys = Objects.requireNonNull(keys, "keys");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * The result of an ingest.
   *
   * @param artifact the stored artifact
   * @param created true if the digest is new, false if the same bytes were held already
   * @param report the report object
   */
  public record Ingested(Artifact artifact, boolean created, ReportInfo report) {}

  /**
   * Ingests a report.
   *
   * @param publisher the checked publisher
   * @param jws the request body, exactly as received (at most {@link #MAX_BYTES})
   * @param expectedDigest the digest of {@code Content-Digest} (64 lowercase hex), or null
   * @return the stored report
   * @throws ReportRefusedException if the report is refused; nothing is stored
   * @throws StoreRejectedException if the store refuses it ({@code DIGEST_MISMATCH}, {@code
   *     CONFLICTING_TYPE}, {@code CONFLICTING_ID_TYPE}, {@code ARTIFACT_DELETED}); nothing is
   *     stored
   */
  public Ingested ingest(Publisher publisher, byte[] jws, @Nullable String expectedDigest) {
    Objects.requireNonNull(publisher, "publisher");
    Sha256 digest = Sha256.of(jws);
    if (expectedDigest != null && !expectedDigest.equals(digest.hex())) {
      throw new StoreRejectedException(
          StoreRejectedException.Reason.DIGEST_MISMATCH,
          "The bytes do not match the expected digest.");
    }
    // PROJ-12: the bytes of a deleted digest are refused before any check or JWKS fetch
    store.refuseIfDeleted(digest);
    Optional<Ingested> held = held(digest);
    if (held.isPresent()) {
      return held.get();
    }
    RecordingLookup lookup = new RecordingLookup(keys);
    Validation<VerifiedReport> verified = ReportVerifier.verify(jws, lookup);
    if (!verified.isValid()) {
      throw refused(verified.violations(), lookup.last);
    }
    VerifiedReport report = verified.value();
    String id = report.credential().id();
    String issuer = report.credential().issuer();
    if (id.length() > ArtifactIds.MAX_LENGTH || !ArtifactIds.isValid(id)) {
      throw new ReportRefusedException(
          ReportRefusedException.Reason.ID_NOT_ACCEPTED,
          "The credential id must be an absolute URI of at most 2048 characters.",
          List.of());
    }
    String payloadJcs = payloadJcs(report.payloadBytes());
    List<List<String>> equivocation = new ArrayList<>();
    ReportRecords.Row row =
        new ReportRecords.Row(
            digest,
            id,
            issuer,
            report.kid(),
            payloadJcs,
            clock.instant().truncatedTo(ChronoUnit.MICROS),
            report.credential());
    StoreResult result;
    try {
      result =
          store.store(
              publisher,
              new StoreRequest(ArtifactType.REPORT.specName(), MEDIA_TYPE, id, digest.hex()),
              new ByteArrayInputStream(jws),
              (handle, stored, outcome) -> {
                List<String> variants = ReportRecords.insert(handle, row);
                if (!variants.isEmpty()) {
                  equivocation.add(variants);
                }
              });
    } catch (IOException e) {
      // Reading a byte array never fails
      throw new UncheckedIOException(e);
    }
    if (!equivocation.isEmpty()) {
      CatalogueMetrics.REPORT_EQUIVOCATIONS.inc();
      LOG.atInfo()
          .setMessage("report.equivocation")
          .addKeyValue("issuer", IssuerJwksFetcher.describe(issuer))
          .addKeyValue("digests", List.copyOf(equivocation.get(0)))
          .log();
    }
    Artifact artifact =
        store.find(result.digest()).orElseThrow(() -> new IllegalStateException("not stored"));
    ReportInfo info =
        records.find(result.digest()).orElseThrow(() -> new IllegalStateException("no report"));
    return new Ingested(artifact, result.outcome() != StoreResult.Outcome.UNCHANGED, info);
  }

  /** The same bytes held already: a report (answered at once) or another type (refused). */
  private Optional<Ingested> held(Sha256 digest) {
    Optional<Artifact> existing = store.find(digest);
    if (existing.isEmpty()) {
      return Optional.empty();
    }
    Artifact artifact = existing.get();
    if (artifact.type() != ArtifactType.REPORT || !artifact.mediaType().equals(MEDIA_TYPE)) {
      throw new StoreRejectedException(
          StoreRejectedException.Reason.CONFLICTING_TYPE,
          "The digest is already held with another artifact type or media type.");
    }
    return records.find(digest).map(info -> new Ingested(artifact, false, info));
  }

  private static ReportRefusedException refused(
      List<Violation> violations, IssuerKeys.@Nullable Lookup lookup) {
    boolean onlyKey =
        violations.size() == 1 && violations.get(0).code() == ViolationCode.UNKNOWN_KEY;
    if (onlyKey && lookup != null) {
      if (lookup.status() == IssuerKeys.Status.UNUSABLE) {
        return new ReportRefusedException(
            ReportRefusedException.Reason.ISSUER_JWKS_UNUSABLE,
            "The issuer publishes no usable JWKS at its issuer URI.",
            List.of());
      }
      if (lookup.status() == IssuerKeys.Status.UNAVAILABLE) {
        return new ReportRefusedException(
            ReportRefusedException.Reason.ISSUER_JWKS_UNAVAILABLE,
            "The issuer's JWKS cannot be fetched right now. Try again later.",
            List.of());
      }
    }
    return new ReportRefusedException(
        ReportRefusedException.Reason.VIOLATIONS,
        "The report breaks "
            + violations.stream()
                .map(v -> v.code().name())
                .distinct()
                .collect(Collectors.joining(", "))
            + ".",
        violations);
  }

  /** SHA-256 (hex) of the payload after JCS; equal for a re-signed report. */
  private static String payloadJcs(byte[] payload) {
    Validation<JsonValue> tree = OffJson.parse(payload);
    Validation<byte[]> canonical =
        tree.isValid() ? Jcs.write(tree.value()) : Validation.invalid(tree.violations());
    if (!canonical.isValid()) {
      // off-core read the payload already; kept so that a refusal never becomes an error
      throw new ReportRefusedException(
          ReportRefusedException.Reason.VIOLATIONS,
          "The payload cannot be canonicalised.",
          canonical.violations());
    }
    return Sha256.of(canonical.value()).hex();
  }

  /** The key lookup of one verification: asks the issuer cache and remembers its answer. */
  private static final class RecordingLookup implements KeyLookup {
    private final IssuerKeys keys;
    private IssuerKeys.@Nullable Lookup last;

    RecordingLookup(IssuerKeys keys) {
      this.keys = keys;
    }

    @Override
    public Optional<P256PublicKey> find(String issuer, String kid, String alg) {
      if (!"ES256".equals(alg)) {
        return Optional.empty();
      }
      IssuerKeys.Lookup lookup = keys.find(issuer, kid);
      last = lookup;
      return Optional.ofNullable(lookup.key());
    }
  }
}
