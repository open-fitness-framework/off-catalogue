package org.openfitnessframework.off.catalogue.store;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.db.Jdbis;
import org.openfitnessframework.off.catalogue.metrics.CatalogueMetrics;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException.Reason;
import org.openfitnessframework.off.catalogue.store.StoreResult.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one write path and the read path of every artifact. Bytes are stored exactly as received,
 * write-once, addressed by their SHA-256 digest: report, profile and definition in PostgreSQL (at
 * most 1 MiB), every other type in the {@link BlobStore}. The blob is written before the row that
 * makes it visible.
 *
 * <p>Every store names its {@link Publisher}. The first publisher of an id owns it, and an id keeps
 * the artifact type of its first publication (report ids have no owner, evidence has no id). The
 * ownership check and the write of a new id happen in one transaction, backed by the unique key of
 * {@code held_id}. Provenance (sub, label, time) is recorded with every new digest and every new id
 * + digest pair.
 */
public final class ArtifactStore {

  /** The largest report, profile or definition: 1 MiB. */
  public static final int MAX_DATABASE_SIZE = 1024 * 1024;

  /** The most refs on one versions page. */
  public static final int MAX_PAGE_SIZE = 1000;

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactStore.class);

  private final Jdbi jdbi;
  private final BlobStore blobStore;
  private final Clock clock;
  private final Path tempDir;

  /**
   * Creates the store.
   *
   * @param dataSource the catalogue database (migrated)
   * @param blobStore the blob store for the blob-store types
   * @param clock the clock for {@code storedAt}
   * @param tempDir directory for blob-type uploads while their digest is computed
   */
  public ArtifactStore(DataSource dataSource, BlobStore blobStore, Clock clock, Path tempDir) {
    this.jdbi = Jdbis.create(dataSource);
    this.blobStore = Objects.requireNonNull(blobStore, "blobStore");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.tempDir = Objects.requireNonNull(tempDir, "tempDir");
  }

  /**
   * Stores an artifact. Validates the request, computes the digest over exactly the received bytes
   * and keeps them write-once. Storing the same bytes again only adds the id.
   *
   * @param publisher the checked publisher (gateway {@code sub} and label)
   * @param request type, media type, id and the expected digest
   * @param content the bytes; read to the end, not closed
   * @return the digest and what changed
   * @throws StoreRejectedException if the artifact is refused; nothing is stored
   * @throws BlobStoreUnavailableException if the blob store cannot be used
   * @throws IOException if reading the content or the temporary file fails
   */
  public StoreResult store(Publisher publisher, StoreRequest request, InputStream content)
      throws IOException {
    return store(publisher, request, content, null);
  }

  /**
   * Work that belongs to the same transaction as a store, e.g. the report row of PROJ-7.
   *
   * <p>Runs after the artifact, id and provenance rows are written (or found), before the commit;
   * an exception rolls the whole store back.
   */
  @FunctionalInterface
  public interface InTransaction {
    /**
     * Runs inside the write transaction.
     *
     * @param handle the transaction's handle
     * @param digest the digest of the stored bytes
     * @param outcome what the store changed so far
     */
    void run(Handle handle, Sha256 digest, Outcome outcome);
  }

  /**
   * Stores an artifact and runs more work in the same transaction, see {@link #store(Publisher,
   * StoreRequest, InputStream)}.
   *
   * @param publisher the checked publisher (gateway {@code sub} and label)
   * @param request type, media type, id and the expected digest
   * @param content the bytes; read to the end, not closed
   * @param inTransaction runs inside the write transaction, or null
   * @return the digest and what changed
   * @throws StoreRejectedException if the artifact is refused; nothing is stored
   * @throws BlobStoreUnavailableException if the blob store cannot be used
   * @throws IOException if reading the content or the temporary file fails
   */
  public StoreResult store(
      Publisher publisher,
      StoreRequest request,
      InputStream content,
      @Nullable InTransaction inTransaction)
      throws IOException {
    Objects.requireNonNull(publisher, "publisher");
    try {
      return storeChecked(publisher, request, content, inTransaction);
    } catch (StoreRejectedException e) {
      LOG.atInfo().setMessage("artifact.store_refused").addKeyValue("reason", e.reason()).log();
      throw e;
    }
  }

  private StoreResult storeChecked(
      Publisher publisher,
      StoreRequest request,
      InputStream content,
      @Nullable InTransaction inTransaction)
      throws IOException {
    ArtifactType type =
        ArtifactType.fromSpecName(request.artifactType())
            .orElseThrow(() ->
                new StoreRejectedException(Reason.UNKNOWN_ARTIFACT_TYPE, "Unknown artifact type."));
    if (!MediaTypes.isValid(request.mediaType())) {
      throw new StoreRejectedException(Reason.INVALID_MEDIA_TYPE, "Invalid media type.");
    }
    String id = request.id();
    if (type.hasIds()) {
      if (id == null) {
        throw new StoreRejectedException(Reason.ID_REQUIRED, "An id is required.");
      }
      if (!ArtifactIds.isValid(id)) {
        throw new StoreRejectedException(
            Reason.INVALID_ID, "The id must be an absolute URI of at most 2048 characters.");
      }
    } else if (id != null) {
      throw new StoreRejectedException(
          Reason.ID_NOT_ALLOWED, "Evidence is held by digest only, without an id.");
    }
    String expected = request.expectedDigest();
    if (expected != null && !Sha256.isValid(expected)) {
      throw new StoreRejectedException(
          Reason.INVALID_EXPECTED_DIGEST,
          "The expected digest must be 64 lowercase hex characters.");
    }
    DocumentSummary document = request.document();
    if (document != null) {
      checkDocument(document, type, id);
    }
    Candidate candidate =
        new Candidate(publisher, type, request.mediaType(), id, expected, document, inTransaction);
    if (id != null) {
      // Early refusal, before any bytes are written; checked again in the transaction
      jdbi.useHandle(handle -> checkHeldId(handle, ArtifactQueries.HELD_ID, candidate, id));
    }
    return type.inDatabase()
        ? storeInDatabase(candidate, content)
        : storeInBlobStore(candidate, content);
  }

  /**
   * Refuses a later store under the id early: another artifact type, or (except for report ids)
   * another owner or none. Does nothing if the id is not held yet. The store checks again in its
   * transaction.
   *
   * @param publisher the checked publisher
   * @param type the artifact type to be stored
   * @param id the id
   * @throws StoreRejectedException with {@code CONFLICTING_ID_TYPE}, {@code
   *     ID_OWNED_BY_ANOTHER_PUBLISHER} or {@code ID_WITHOUT_OWNER}
   */
  public void checkIdAccess(Publisher publisher, ArtifactType type, String id) {
    Candidate candidate =
        new Candidate(publisher, type, "application/octet-stream", id, null, null, null);
    jdbi.useHandle(handle -> checkHeldId(handle, ArtifactQueries.HELD_ID, candidate, id));
  }

  private record Candidate(
      Publisher publisher,
      ArtifactType type,
      String mediaType,
      @Nullable String id,
      @Nullable String expected,
      @Nullable DocumentSummary document,
      @Nullable InTransaction inTransaction) {}

  private static void checkDocument(
      DocumentSummary document, ArtifactType type, @Nullable String id) {
    if (document.type() != type || !document.id().equals(id)) {
      throw new StoreRejectedException(
          Reason.INVALID_DOCUMENT, "The document summary does not fit the artifact type or id.");
    }
    int length = document.version().length();
    if (length < 1 || length > DocumentSummary.MAX_VERSION_LENGTH) {
      throw new StoreRejectedException(
          Reason.INVALID_DOCUMENT,
          "The version must have 1 to " + DocumentSummary.MAX_VERSION_LENGTH + " characters.");
    }
  }

  /**
   * Refuses the store if the id has another artifact type or, unless it is a report id, another
   * owner or none. Does nothing if the id is not held yet.
   */
  private static void checkHeldId(Handle handle, String sql, Candidate candidate, String id) {
    handle
        .createQuery(sql)
        .bind(0, id)
        .map((rs, ctx) -> new HeldId(rs.getString("artifact_type"), rs.getString("owner_sub")))
        .findOne()
        .ifPresent(held -> checkHeldId(held, candidate));
  }

  private record HeldId(String artifactType, @Nullable String ownerSub) {}

  private static void checkHeldId(HeldId held, Candidate candidate) {
    if (!held.artifactType().equals(candidate.type().specName())) {
      throw new StoreRejectedException(
          Reason.CONFLICTING_ID_TYPE, "The id is already held with another artifact type.");
    }
    if (candidate.type() == ArtifactType.REPORT) {
      return;
    }
    String owner = held.ownerSub();
    if (owner == null) {
      throw new StoreRejectedException(
          Reason.ID_WITHOUT_OWNER, "The id has no owner yet; an operator has to assign one.");
    }
    if (!owner.equals(candidate.publisher().sub())) {
      throw new StoreRejectedException(
          Reason.ID_OWNED_BY_ANOTHER_PUBLISHER, "The id belongs to another publisher.");
    }
  }

  private StoreResult storeInDatabase(Candidate candidate, InputStream content) throws IOException {
    MessageDigest md = Sha256.newMessageDigest();
    byte[] bytes = new DigestInputStream(content, md).readNBytes(MAX_DATABASE_SIZE + 1);
    if (bytes.length > MAX_DATABASE_SIZE) {
      throw new StoreRejectedException(
          Reason.TOO_LARGE, "A " + candidate.type().specName() + " must not be larger than 1 MiB.");
    }
    Sha256 digest = checkDigest(candidate, md);
    refuseIfDeleted(digest);
    return persist(candidate, digest, bytes.length, bytes);
  }

  private StoreResult storeInBlobStore(Candidate candidate, InputStream content)
      throws IOException {
    Files.createDirectories(tempDir);
    Path temp = Files.createTempFile(tempDir, "ofc-upload-", ".tmp");
    try {
      MessageDigest md = Sha256.newMessageDigest();
      long size;
      try (OutputStream out = Files.newOutputStream(temp)) {
        size = new DigestInputStream(content, md).transferTo(out);
      }
      Sha256 digest = checkDigest(candidate, md);
      // PROJ-12: the bytes of a deleted digest never reach the blob store again
      refuseIfDeleted(digest);
      Optional<Artifact> existing = find(digest);
      if (existing.isPresent()) {
        // Held already: refuse a different type or media type, otherwise only add the id
        checkSameKind(existing.get(), candidate);
      } else if (blobStore.put(digest, temp, size) == BlobStore.PutOutcome.ALREADY_EXISTS) {
        LOG.atDebug().setMessage("blob.exists").addKeyValue("digest", digest.toString()).log();
      }
      return persist(candidate, digest, size, null);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static Sha256 checkDigest(Candidate candidate, MessageDigest md) {
    Sha256 digest = Sha256.ofBytes(md.digest());
    String expected = candidate.expected();
    if (expected != null && !expected.equals(digest.hex())) {
      throw new StoreRejectedException(
          Reason.DIGEST_MISMATCH, "The bytes do not match the expected digest.");
    }
    return digest;
  }

  private static void checkSameKind(Artifact existing, Candidate candidate) {
    if (existing.type() != candidate.type()
        || !existing.mediaType().equals(candidate.mediaType())) {
      throw new StoreRejectedException(
          Reason.CONFLICTING_TYPE,
          "The digest is already held with another artifact type or media type.");
    }
  }

  private StoreResult persist(
      Candidate candidate, Sha256 digest, long size, byte @Nullable [] bytes) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
    Publisher publisher = candidate.publisher();
    String location = candidate.type().inDatabase() ? "database" : "blob";
    StoreResult result =
        jdbi.inTransaction(handle -> {
          // PROJ-12: a deletion of the same digest runs before or after this transaction, never in
          // between; a deleted digest is never stored again while its tombstone stands
          lock(handle, digest);
          Optional<Tombstone> deleted = tombstone(handle, digest);
          if (deleted.isPresent()) {
            throw new StoreRejectedException(deleted.get());
          }
          int inserted =
              handle
                  .createUpdate(ArtifactQueries.INSERT_ARTIFACT)
                  .bind(0, digest.hex())
                  .bind(1, candidate.type().specName())
                  .bind(2, candidate.mediaType())
                  .bind(3, size)
                  .bind(4, nowUtc)
                  .bind(5, location)
                  .bind(6, bytes)
                  .execute();
          // Another caller may have stored the digest first; its row is visible now
          Artifact stored =
              find(handle, digest)
                  .orElseThrow(() -> new IllegalStateException("Artifact row missing."));
          checkSameKind(stored, candidate);
          if (inserted > 0) {
            handle
                .createUpdate(ArtifactQueries.INSERT_PROVENANCE)
                .bind(0, digest.hex())
                .bind(1, publisher.sub())
                .bind(2, publisher.label())
                .bind(3, nowUtc)
                .execute();
          }
          String id = candidate.id();
          int idAdded = 0;
          if (id != null) {
            // A parallel first store of the same id waits here until the other one commits
            handle
                .createUpdate(ArtifactQueries.INSERT_HELD_ID)
                .bind(0, id)
                .bind(1, candidate.type().specName())
                .bind(2, candidate.type() == ArtifactType.REPORT ? null : publisher.sub())
                .bind(3, nowUtc)
                .execute();
            checkHeldId(handle, ArtifactQueries.HELD_ID_FOR_SHARE, candidate, id);
            idAdded =
                handle
                    .createUpdate(ArtifactQueries.INSERT_ID)
                    .bind(0, id)
                    .bind(1, digest.hex())
                    .bind(2, OffsetDateTime.ofInstant(stored.storedAt(), ZoneOffset.UTC))
                    .execute();
            if (idAdded > 0) {
              handle
                  .createUpdate(ArtifactQueries.INSERT_ID_PROVENANCE)
                  .bind(0, id)
                  .bind(1, digest.hex())
                  .bind(2, publisher.sub())
                  .bind(3, publisher.label())
                  .bind(4, nowUtc)
                  .execute();
            }
          }
          DocumentSummary document = candidate.document();
          if (document != null && id != null) {
            insertVersion(handle, document, digest);
          }
          Outcome outcome =
              inserted > 0 ? Outcome.STORED : idAdded > 0 ? Outcome.ID_ADDED : Outcome.UNCHANGED;
          InTransaction more = candidate.inTransaction();
          if (more != null) {
            more.run(handle, digest, outcome);
          }
          return new StoreResult(digest, outcome);
        });
    if (result.outcome() == Outcome.STORED) {
      CatalogueMetrics.ARTIFACTS_STORED.labelValues(candidate.type().specName()).inc();
      LOG.atInfo()
          .setMessage("artifact.stored")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", candidate.type().specName())
          .addKeyValue("size", size)
          .addKeyValue("location", candidate.type().inDatabase() ? "database" : blobStore.kind())
          .log();
    } else if (result.outcome() == Outcome.ID_ADDED) {
      LOG.atInfo()
          .setMessage("artifact.id_added")
          .addKeyValue("digest", digest.toString())
          .addKeyValue("artifactType", candidate.type().specName())
          .log();
    }
    return result;
  }

  /**
   * Records the version of a document; refuses it if its id + version names another digest. A
   * parallel first store of the same id + version waits on the unique key until the other one
   * commits or rolls back.
   */
  private static void insertVersion(Handle handle, DocumentSummary document, Sha256 digest) {
    handle
        .createUpdate(ArtifactQueries.INSERT_VERSION)
        .bind(0, digest.hex())
        .bind(1, document.id())
        .bind(2, document.version())
        .bind(3, document.type().specName())
        .bind(4, document.name())
        .bind(5, document.kind())
        .bind(6, document.purposeId())
        .execute();
    Optional<Sha256> named = digestOfVersion(handle, document.id(), document.version());
    if (named.isEmpty()) {
      throw new StoreRejectedException(
          Reason.INVALID_DOCUMENT, "The digest is already recorded with another id or version.");
    }
    if (!named.get().equals(digest)) {
      throw new StoreRejectedException(
          Reason.VERSION_TAKEN, "This version of the id is already held with other bytes.");
    }
  }

  /**
   * The digest an id + version of a profile or definition names.
   *
   * @param id the document id, compared exactly
   * @param version the version, compared exactly
   * @return the digest, or empty if the id + version is not held
   */
  public Optional<Sha256> digestOfVersion(String id, String version) {
    return jdbi.withHandle(handle -> digestOfVersion(handle, id, version));
  }

  private static Optional<Sha256> digestOfVersion(Handle handle, String id, String version) {
    return handle
        .createQuery(ArtifactQueries.DIGEST_OF_VERSION)
        .bind(0, id)
        .bind(1, version)
        .map((rs, ctx) -> new Sha256(rs.getString(1)))
        .findOne();
  }

  /**
   * The document summary of a published profile or definition.
   *
   * @param digest the digest
   * @return the summary, or empty for other artifacts and unknown digests
   */
  public Optional<DocumentSummary> summary(Sha256 digest) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ArtifactQueries.SUMMARY_OF_DIGEST)
            .bind(0, digest.hex())
            .map((rs, ctx) -> summary(rs))
            .findOne());
  }

  private static DocumentSummary summary(ResultSet rs) throws SQLException {
    ArtifactType type =
        ArtifactType.fromSpecName(rs.getString("artifact_type"))
            .orElseThrow(() -> new IllegalStateException("Unknown artifact type in the database."));
    return new DocumentSummary(
        type,
        rs.getString("id"),
        rs.getString("version"),
        rs.getString("name"),
        rs.getString("kind"),
        rs.getString("purpose_id"));
  }

  /**
   * The bytes of an assertion definition held under exactly this id + digest.
   *
   * @param id the id, compared exactly
   * @param digest the digest
   * @return the stored bytes, or empty if the pair is not held or is not a definition
   */
  public Optional<byte[]> definitionContent(String id, Sha256 digest) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ArtifactQueries.DEFINITION_CONTENT)
            .bind(0, id)
            .bind(1, digest.hex())
            .mapTo(byte[].class)
            .findOne());
  }

  /**
   * Finds an artifact by digest.
   *
   * @param digest the digest
   * @return its metadata, or empty if the catalogue does not hold it
   */
  public Optional<Artifact> find(Sha256 digest) {
    return jdbi.withHandle(handle -> find(handle, digest));
  }

  /**
   * The publisher label recorded when a digest was first stored.
   *
   * @param digest the digest
   * @return the label, or empty if none was recorded (or the digest is not held)
   */
  public Optional<String> publisherLabel(Sha256 digest) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ArtifactQueries.LABEL_OF_DIGEST)
            .bind(0, digest.hex())
            .map((rs, ctx) -> Optional.ofNullable(rs.getString(1)))
            .findOne()
            .flatMap(label -> label));
  }

  static Optional<Artifact> find(Handle handle, Sha256 digest) {
    return handle
        .createQuery(ArtifactQueries.FIND_BY_DIGEST)
        .bind(0, digest.hex())
        .map((rs, ctx) -> artifact(rs))
        .findOne();
  }

  private static Artifact artifact(ResultSet rs) throws SQLException {
    String typeName = rs.getString("artifact_type");
    ArtifactType type =
        ArtifactType.fromSpecName(typeName)
            .orElseThrow(() -> new IllegalStateException("Unknown artifact type in the database."));
    return new Artifact(
        new Sha256(rs.getString("digest")),
        type,
        rs.getString("media_type"),
        rs.getLong("size"),
        rs.getObject("stored_at", OffsetDateTime.class).toInstant());
  }

  /**
   * Whether the artifact is held under the id (the exact {@code ArtifactRef}).
   *
   * @param id the id, compared exactly
   * @param digest the digest
   * @return true if the pair is held
   */
  public boolean isHeldUnder(String id, Sha256 digest) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ArtifactQueries.HELD_UNDER)
            .bind(0, id)
            .bind(1, digest.hex())
            .mapTo(Integer.class)
            .findOne()
            .isPresent());
  }

  /**
   * The ids an artifact is held under, sorted.
   *
   * @param digest the digest
   * @param limit the most ids to return
   * @return at most {@code limit} ids in byte order
   */
  public List<String> ids(Sha256 digest, int limit) {
    return jdbi.withHandle(handle ->
        handle
            .createQuery(ArtifactQueries.IDS_OF_DIGEST)
            .bind(0, digest.hex())
            .bind(1, limit)
            .mapTo(String.class)
            .list());
  }

  /**
   * One page of the refs held for an id, oldest first ({@code storedAt}, then digest).
   *
   * @param id the id, compared exactly
   * @param cursor the opaque cursor from the previous page, or null for the first page
   * @param limit page size, 1 to 1000
   * @return the page, with the cursor of the next one if there are more
   * @throws InvalidCursorException if the cursor is malformed or belongs to another id
   */
  public VersionsPage versions(String id, @Nullable String cursor, int limit) {
    if (limit < 1 || limit > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("limit must be 1 to " + MAX_PAGE_SIZE);
    }
    VersionsCursor after = cursor == null ? null : VersionsCursor.decode(cursor, id);
    List<ArtifactRef> rows =
        jdbi.withHandle(handle -> {
          var query =
              handle.createQuery(
                  after == null ? ArtifactQueries.VERSIONS_FIRST : ArtifactQueries.VERSIONS_AFTER);
          query.bind(0, id);
          int next = 1;
          if (after != null) {
            query.bind(next++, OffsetDateTime.ofInstant(after.storedAt(), ZoneOffset.UTC));
            query.bind(next++, after.digest().hex());
          }
          query.bind(next, limit + 1);
          return query
              .map((rs, ctx) ->
                  new ArtifactRef(
                      id,
                      artifact(rs),
                      rs.getString("publisher_label"),
                      rs.getString("version"),
                      instantOrNull(rs, "withdrawn_at")))
              .list();
        });
    if (rows.size() <= limit) {
      return new VersionsPage(rows, null);
    }
    List<ArtifactRef> page = new ArrayList<>(rows.subList(0, limit));
    Artifact last = page.get(page.size() - 1).artifact();
    return new VersionsPage(page, new VersionsCursor(last.storedAt(), last.digest()).encode(id));
  }

  /**
   * Refuses the bytes of a deleted digest before anything is written.
   *
   * @param digest the digest
   * @throws StoreRejectedException with {@code ARTIFACT_DELETED} if the digest has a tombstone
   */
  public void refuseIfDeleted(Sha256 digest) {
    Optional<Tombstone> deleted = tombstone(digest);
    if (deleted.isPresent()) {
      throw new StoreRejectedException(deleted.get());
    }
  }

  /**
   * The tombstone of a legally deleted digest (PROJ-12).
   *
   * @param digest the digest
   * @return the tombstone, or empty if the digest is not deleted
   */
  public Optional<Tombstone> tombstone(Sha256 digest) {
    return jdbi.withHandle(handle -> tombstone(handle, digest));
  }

  /**
   * When a digest was withdrawn from search (PROJ-12).
   *
   * @param digest the digest
   * @return the withdrawal time, or empty if the digest is not withdrawn (or not held)
   */
  public Optional<Instant> withdrawnAt(Sha256 digest) {
    return jdbi.withHandle(handle -> withdrawnAt(handle, digest));
  }

  static Optional<Instant> withdrawnAt(Handle handle, Sha256 digest) {
    return handle
        .createQuery(ArtifactQueries.WITHDRAWN_AT)
        .bind(0, digest.hex())
        .map((rs, ctx) -> rs.getObject(1, OffsetDateTime.class).toInstant())
        .findOne();
  }

  /**
   * Which of the given digests are withdrawn (PROJ-12: definitions pinned by a new profile).
   *
   * @param digests the digests
   * @return the withdrawn ones
   */
  public Set<Sha256> withdrawnAmong(Collection<Sha256> digests) {
    if (digests.isEmpty()) {
      return Set.of();
    }
    String[] hex = digests.stream().map(Sha256::hex).distinct().toArray(String[]::new);
    return jdbi.withHandle(handle ->
        handle
            .createQuery(WithdrawalQueries.WITHDRAWN_OF)
            .bindArray(0, String.class, (Object[]) hex)
            .map((rs, ctx) -> new Sha256(rs.getString(1)))
            .collect(java.util.stream.Collectors.toSet()));
  }

  /** Takes the transaction-scoped lock of a digest (store, withdrawal and deletion). */
  static void lock(Handle handle, Sha256 digest) {
    handle
        .createQuery(ArtifactQueries.LOCK_DIGEST)
        .bind(0, ArtifactQueries.lockKey(digest))
        .mapTo(Integer.class)
        .one();
  }

  static Optional<Tombstone> tombstone(Handle handle, Sha256 digest) {
    return handle
        .createQuery(ArtifactQueries.TOMBSTONE)
        .bind(0, digest.hex())
        .map((rs, ctx) ->
            new Tombstone(
                new Sha256(rs.getString("digest")),
                ArtifactType.fromSpecName(rs.getString("artifact_type"))
                    .orElseThrow(
                        () -> new IllegalStateException("Unknown artifact type in the database.")),
                rs.getObject("deleted_at", OffsetDateTime.class).toInstant(),
                DeletionReason.fromCategory(rs.getString("reason"))
                    .orElseThrow(() ->
                        new IllegalStateException("Unknown deletion reason in the database."))))
        .findOne();
  }

  private static @Nullable Instant instantOrNull(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  /**
   * Opens the bytes of an artifact. Bytes from PostgreSQL are read at once (at most 1 MiB); bytes
   * from the blob store are streamed.
   *
   * @param artifact an artifact found by {@link #find}
   * @return the stored bytes; the caller closes the stream
   * @throws BlobNotFoundException if the bytes are gone (no object in the blob store, or the row
   *     was erased by a legal deletion since the artifact was found)
   * @throws BlobStoreUnavailableException if the blob store cannot be used
   */
  public InputStream open(Artifact artifact) {
    if (artifact.inBlobStore()) {
      return blobStore.open(artifact.digest());
    }
    byte[] bytes =
        jdbi.withHandle(handle ->
            handle
                .createQuery(ArtifactQueries.CONTENT_BY_DIGEST)
                .bind(0, artifact.digest().hex())
                .mapTo(byte[].class)
                .findOne()
                // Erased by a legal deletion since it was found (PROJ-12)
                .orElseThrow(() -> new BlobNotFoundException(artifact.digest())));
    return new ByteArrayInputStream(bytes);
  }

  /**
   * Checks that the bytes of an artifact can be served, without reading them.
   *
   * @param artifact an artifact found by {@link #find}
   * @return true if the bytes exist (always for PostgreSQL artifacts)
   * @throws BlobStoreUnavailableException if the blob store cannot be used
   */
  public boolean bytesAvailable(Artifact artifact) {
    return !artifact.inBlobStore() || blobStore.exists(artifact.digest());
  }
}
