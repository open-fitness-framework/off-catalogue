package org.openfitnessframework.off.catalogue.publication;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.ProfileIndex;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.PublicationRejectedException.Reason;
import org.openfitnessframework.off.catalogue.store.ArtifactIds;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.DocumentSummary;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.StoreResult;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.definition.DefinitionEntry;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.Requirement;

/**
 * Publishes assertion definitions and fitness profiles. off-core checks every document: the
 * structure of both, a definition's compilable {@code parameterSchema}, and a profile's
 * requirements against the definitions they pin, which must be held in the catalogue with that
 * exact id + digest. The bytes are then stored exactly as received, as {@code application/json},
 * with the document's id + version naming the digest (immutable versions).
 *
 * <p>Order of checks: expected digest, off-core structure, id and version length, owner and type
 * lock of the id, taken version, then (profiles) the pinned definitions and the requirement check.
 * The store checks owner, type lock and version again in its transaction.
 */
public final class DocumentPublication {

  /** The media type profiles and definitions are stored and served with. */
  public static final String MEDIA_TYPE = "application/json";

  private static final String REQUIREMENTS = "/requirements/";

  private final ArtifactStore store;

  /**
   * Creates the publication service.
   *
   * @param store the artifact store
   */
  public DocumentPublication(ArtifactStore store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  /**
   * Publishes an assertion definition.
   *
   * @param publisher the checked publisher
   * @param bytes the document exactly as received (at most 1 MiB)
   * @param expectedDigest the digest the caller expects (64 lowercase hex), or null
   * @return the digest, whether something was stored, and the document summary
   * @throws PublicationRejectedException if a document check refuses it
   * @throws StoreRejectedException if the id or version cannot be used (owner, type lock, taken
   *     version)
   */
  public PublicationResult publishDefinition(
      Publisher publisher, byte[] bytes, @Nullable String expectedDigest) {
    Sha256 digest = digest(bytes, expectedDigest);
    store.refuseIfDeleted(digest);
    Validation<AssertionDefinition> read = AssertionDefinition.read(bytes);
    if (!read.isValid()) {
      throw refused(Reason.INVALID_DEFINITION, read.violations(), "");
    }
    AssertionDefinition definition = read.value();
    // The parameterSchema is compiled exactly as an evaluator would: as a generic-only entry
    Validation<SupportedDefinitions> compiled =
        SupportedDefinitions.build(
            List.of(DefinitionEntry.genericOnly(ref(definition.id(), digest), bytes)));
    if (!compiled.isValid()) {
      throw refused(Reason.INVALID_DEFINITION, compiled.violations(), "/0");
    }
    DocumentSummary summary =
        DocumentSummary.definition(
            definition.id(), definition.version(), definition.name(), definition.kind().specName());
    checkLengths(summary);
    checkBeforeStore(publisher, summary, digest);
    return store(publisher, summary, digest, bytes, null);
  }

  /**
   * Publishes a fitness profile.
   *
   * @param publisher the checked publisher
   * @param bytes the document exactly as received (at most 1 MiB)
   * @param expectedDigest the digest the caller expects (64 lowercase hex), or null
   * @return the digest, whether something was stored, and the document summary
   * @throws PublicationRejectedException if a document check refuses it
   * @throws StoreRejectedException if the id or version cannot be used (owner, type lock, taken
   *     version)
   */
  public PublicationResult publishProfile(
      Publisher publisher, byte[] bytes, @Nullable String expectedDigest) {
    Sha256 digest = digest(bytes, expectedDigest);
    store.refuseIfDeleted(digest);
    Validation<FitnessProfile> read = FitnessProfile.read(bytes);
    if (!read.isValid()) {
      throw refused(Reason.INVALID_PROFILE, read.violations(), "");
    }
    FitnessProfile profile = read.value();
    DocumentSummary summary =
        DocumentSummary.profile(
            profile.id(), profile.version(), profile.name(), profile.purpose().id());
    checkLengths(summary);
    checkBeforeStore(publisher, summary, digest);
    // PROJ-12: an identical re-publish of a stored profile is answered as before
    checkRequirements(profile, store.find(digest).isEmpty());
    // PROJ-8: the search index of the profile, in the store's transaction
    return store(
        publisher,
        summary,
        digest,
        bytes,
        (handle, stored, outcome) -> ProfileIndex.index(handle, stored, profile));
  }

  private static Sha256 digest(byte[] bytes, @Nullable String expectedDigest) {
    Sha256 digest = Sha256.of(bytes);
    if (expectedDigest != null && !expectedDigest.equals(digest.hex())) {
      throw new PublicationRejectedException(
          Reason.DIGEST_MISMATCH, "The bytes do not match the expected digest.", List.of());
    }
    return digest;
  }

  private static void checkLengths(DocumentSummary summary) {
    if (summary.version().length() > DocumentSummary.MAX_VERSION_LENGTH) {
      throw new PublicationRejectedException(
          Reason.VERSION_TOO_LONG,
          "The version is longer than " + DocumentSummary.MAX_VERSION_LENGTH + " characters.",
          List.of(
              new PublicationViolation(
                  Reason.VERSION_TOO_LONG.name(),
                  "/version",
                  "version must have at most "
                      + DocumentSummary.MAX_VERSION_LENGTH
                      + " characters")));
    }
    if (!ArtifactIds.isValid(summary.id())) {
      throw new PublicationRejectedException(
          Reason.ID_NOT_ACCEPTED,
          "The id is not an absolute URI of at most " + ArtifactIds.MAX_LENGTH + " characters.",
          List.of(
              new PublicationViolation(
                  Reason.ID_NOT_ACCEPTED.name(),
                  "/id",
                  "id must be an RFC 3986 absolute URI of at most "
                      + ArtifactIds.MAX_LENGTH
                      + " characters")));
    }
  }

  /** Owner and type lock of the id, then the version: before the expensive checks. */
  private void checkBeforeStore(Publisher publisher, DocumentSummary summary, Sha256 digest) {
    store.checkIdAccess(publisher, summary.type(), summary.id());
    Optional<Sha256> named = store.digestOfVersion(summary.id(), summary.version());
    if (named.isPresent() && !named.get().equals(digest)) {
      throw new StoreRejectedException(
          StoreRejectedException.Reason.VERSION_TAKEN,
          "This version of the id is already held with other bytes.");
    }
  }

  private void checkRequirements(FitnessProfile profile, boolean newDigest) {
    List<Requirement> requirements = profile.requirements();
    // Each pinned definition is looked up once, however many requirements pin it (EC-3)
    Map<ArtifactRef, Optional<byte[]>> found = new LinkedHashMap<>();
    List<PublicationViolation> unresolved = new ArrayList<>();
    for (int i = 0; i < requirements.size(); i++) {
      ArtifactRef ref = requirements.get(i).statement().definition();
      if (found.computeIfAbsent(ref, this::definitionBytes).isEmpty()) {
        unresolved.add(
            new PublicationViolation(
                Reason.UNRESOLVED_DEFINITION.name(),
                REQUIREMENTS + i + "/statement/definition",
                "the catalogue holds no definition " + ref.id() + " with this digest"));
      }
    }
    if (!unresolved.isEmpty()) {
      throw new PublicationRejectedException(
          Reason.UNRESOLVED_DEFINITION,
          "A requirement pins a definition the catalogue does not hold with that id and digest.",
          unresolved);
    }
    if (newDigest) {
      checkNotWithdrawn(requirements);
    }
    List<DefinitionEntry> entries = new ArrayList<>();
    found.forEach(
        (ref, bytes) -> entries.add(DefinitionEntry.genericOnly(ref, bytes.orElseThrow())));
    Validation<SupportedDefinitions> definitions = SupportedDefinitions.build(entries);
    if (!definitions.isValid()) {
      // Stored definitions were accepted by the same checks; this is a defect, not a client error
      throw new IllegalStateException("A stored definition no longer passes the off-core checks.");
    }
    Validation<?> checked = definitions.value().checkRequirements(profile);
    if (!checked.isValid()) {
      throw refused(Reason.INVALID_PROFILE, checked.violations(), "");
    }
  }

  /** PROJ-12 AC-9: a new profile must not pin a withdrawn definition. */
  private void checkNotWithdrawn(List<Requirement> requirements) {
    List<Sha256> pinned = new ArrayList<>();
    for (Requirement requirement : requirements) {
      pinned.add(new Sha256(requirement.statement().definition().digest().value()));
    }
    Set<Sha256> withdrawn = store.withdrawnAmong(pinned);
    if (withdrawn.isEmpty()) {
      return;
    }
    List<PublicationViolation> violations = new ArrayList<>();
    for (int i = 0; i < requirements.size(); i++) {
      ArtifactRef ref = requirements.get(i).statement().definition();
      if (withdrawn.contains(pinned.get(i))) {
        violations.add(
            new PublicationViolation(
                Reason.DEFINITION_WITHDRAWN.name(),
                REQUIREMENTS + i + "/statement/definition",
                "the definition " + ref.id() + " with this digest is withdrawn"));
      }
    }
    throw new PublicationRejectedException(
        Reason.DEFINITION_WITHDRAWN,
        "A requirement pins a definition its publisher has withdrawn.",
        violations);
  }

  private Optional<byte[]> definitionBytes(ArtifactRef ref) {
    Digest digest = ref.digest();
    if (!Sha256.ALGORITHM.equals(digest.algorithm()) || !ArtifactIds.isValid(ref.id())) {
      return Optional.empty();
    }
    return Sha256.parse(digest.value()).flatMap(sha -> store.definitionContent(ref.id(), sha));
  }

  private PublicationResult store(
      Publisher publisher,
      DocumentSummary summary,
      Sha256 digest,
      byte[] bytes,
      ArtifactStore.@Nullable InTransaction inTransaction) {
    StoreResult result;
    try {
      result =
          store.store(
              publisher,
              new StoreRequest(
                  summary.type().specName(), MEDIA_TYPE, summary.id(), digest.hex(), summary),
              new ByteArrayInputStream(bytes),
              inTransaction);
    } catch (IOException e) {
      // Bytes in memory are stored in PostgreSQL: no stream or temporary file can fail
      throw new UncheckedIOException(e);
    }
    return new PublicationResult(
        result.digest(), result.outcome() != StoreResult.Outcome.UNCHANGED, summary);
  }

  private static ArtifactRef ref(String id, Sha256 digest) {
    return new ArtifactRef(id, Digest.sha256(digest.hex()).value());
  }

  /**
   * The violations as refusal; {@code prefix} (off-core's entry index) is removed from pointers so
   * that they point into the document.
   */
  private static PublicationRejectedException refused(
      Reason reason, List<Violation> violations, String prefix) {
    List<PublicationViolation> list = new ArrayList<>();
    for (Violation v : violations) {
      String pointer = v.pointer();
      if (!prefix.isEmpty()
          && pointer.startsWith(prefix)
          && (pointer.length() == prefix.length() || pointer.charAt(prefix.length()) == '/')) {
        pointer = pointer.substring(prefix.length());
      }
      list.add(new PublicationViolation(v.code().name(), pointer, v.message()));
    }
    String what = reason == Reason.INVALID_DEFINITION ? "definition" : "profile";
    return new PublicationRejectedException(
        reason, "off-core refuses the " + what + "; see the violations.", list);
  }
}
