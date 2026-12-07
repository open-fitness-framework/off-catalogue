package org.openfitnessframework.off.catalogue.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.fetch.FetchException;
import org.openfitnessframework.off.catalogue.ingest.IssuerKeys;
import org.openfitnessframework.off.catalogue.ingest.ReportIngest;
import org.openfitnessframework.off.catalogue.ingest.ReportRecords;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.issuer.IssuerDirectory;
import org.openfitnessframework.off.catalogue.issuer.IssuerEntry;
import org.openfitnessframework.off.catalogue.issuer.IssuerFilter;
import org.openfitnessframework.off.catalogue.issuer.KidUse;
import org.openfitnessframework.off.catalogue.ownership.OwnershipAdmin;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.DocumentPublication;
import org.openfitnessframework.off.catalogue.publication.PublicationRejectedException;
import org.openfitnessframework.off.catalogue.store.ArtifactDeletedException;
import org.openfitnessframework.off.catalogue.store.ArtifactRef;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.DeletionReason;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.LegalDeletion;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.StoreResult;
import org.openfitnessframework.off.catalogue.store.TestDatabase;
import org.openfitnessframework.off.catalogue.store.Tombstone;
import org.openfitnessframework.off.catalogue.store.Withdrawals;

/**
 * PROJ-12 on embedded PostgreSQL: withdrawal and reinstatement (AC-1 to AC-3, AC-5), their effect
 * on search and publication (AC-6, AC-8 to AC-10), legal deletion (AC-11 to AC-14, AC-16, AC-17),
 * lifting it (AC-18, AC-19) and the edge cases EC-1 to EC-7, EC-9, EC-10.
 */
class WithdrawalAndDeletionTest {

  static final Publisher ALICE = new Publisher("alice", "Alice");
  static final Publisher BOB = new Publisher("bob", "Bob");
  static final String ISSUER = "https://issuer-a.test/jwks";
  static final String ASSET = "https://data.example/buildings";
  static final String CHECK = "https://defs.example/check";
  static final String PURPOSE = "https://purposes.example/planning";
  static final String PROFILE = "https://profiles.example/planning";

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private FileBlobStore blobStore;
  private ReportIngest ingest;
  private DocumentPublication publication;
  private ReportSearch search;
  private ProfileSearch profiles;
  private Withdrawals withdrawals;
  private LegalDeletion deletion;
  private ReportRecords records;
  private final Map<String, byte[]> jwks = new ConcurrentHashMap<>();
  private final TestReports.IssuerKey key1 = TestReports.generate("https://issuer-a.test/keys/1");
  private final TestReports.IssuerKey key2 = TestReports.generate("https://issuer-a.test/keys/2");
  private String checkDigest;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = new TestDatabase();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void setUp() throws SQLException {
    pool = postgres.newDatabase();
    Clock clock = new ReportSearchTest.TickingClock(Instant.parse("2026-12-07T12:00:00Z"));
    blobStore = new FileBlobStore(blobs);
    store = new ArtifactStore(pool, blobStore, clock, temp);
    IssuerKeys keys = new IssuerKeys(this::fetch, Clock.systemUTC(), IssuerKeys.Settings.DEFAULTS);
    records = new ReportRecords(pool);
    ingest = new ReportIngest(store, records, keys, clock);
    publication = new DocumentPublication(store);
    search = new ReportSearch(pool);
    profiles = new ProfileSearch(pool);
    withdrawals = new Withdrawals(pool, clock);
    deletion = new LegalDeletion(pool, clock);
    jwks.put(ISSUER, TestReports.jwksOf(key1, key2));
    String check = definition(CHECK, "1");
    checkDigest = digest(check);
    publication.publishDefinition(ALICE, bytes(check), null);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private byte[] fetch(String issuer) throws FetchException {
    byte[] answer = jwks.get(issuer);
    if (answer == null) {
      throw new FetchException("status 404");
    }
    return answer;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private byte[] reportBytes(TestReports.IssuerKey key, String id, String snapshot, String record) {
    return TestReports.sign(
        key, payload(ISSUER, id, SearchFixtures.Subject.of(ASSET, snapshot), List.of(record)));
  }

  private String passed(String id) {
    return record(id, CHECK, checkDigest, "{}", "earl:passed");
  }

  private Sha256 report(Publisher publisher, byte[] jws) {
    return ingest.ingest(publisher, jws, null).artifact().digest();
  }

  private Sha256 publishProfile(Publisher publisher, String version) {
    String document =
        profile(PROFILE, version, PURPOSE, List.of(requirement("r1", CHECK, checkDigest, "{}")));
    return publication.publishProfile(publisher, bytes(document), null).digest();
  }

  private Sha256 storeBlob(Publisher publisher, String type, @Nullable String id, String content)
      throws IOException {
    return store
        .store(
            publisher,
            new StoreRequest(type, "text/plain", id, null),
            new ByteArrayInputStream(bytes(content)))
        .digest();
  }

  private List<Sha256> listed(ReportFilter filter) {
    return search.page(filter, null, 1000).items().stream().map(ReportItem::digest).toList();
  }

  private List<Sha256> listedProfiles(boolean include) {
    return profiles.page(new ProfileFilter(null, null, null, include), null, 1000).items().stream()
        .map(ProfileItem::digest)
        .toList();
  }

  private long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private long rowsOf(String table, Sha256 digest) throws SQLException {
    return count("SELECT count(*) FROM " + table + " WHERE digest = '" + digest.hex() + "'");
  }

  // --- withdrawal ---

  @Test
  void aReportIsWithdrawnByItsFirstPublisherAndHiddenFromSearchOnly() throws SQLException {
    Sha256 digest = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    Sha256 other = report(ALICE, reportBytes(key1, "https://r.test/2", "s2", passed("a")));

    Withdrawals.Result first = withdrawals.withdraw("alice", digest);
    assertThat(first.changed()).isTrue();
    assertThat(first.withdrawnAt()).isNotNull();
    // AC-1: repeating changes nothing and keeps the time
    Withdrawals.Result again = withdrawals.withdraw("alice", digest);
    assertThat(again.changed()).isFalse();
    assertThat(again.withdrawnAt()).isEqualTo(first.withdrawnAt());

    // AC-6: hidden by default, listed with withdrawnAt on include
    assertThat(listed(ReportFilter.builder().build())).containsExactly(other);
    ReportPage included =
        search.page(ReportFilter.builder().includeWithdrawn(true).build(), null, 10);
    assertThat(included.items()).extracting(ReportItem::digest).containsExactly(other, digest);
    assertThat(included.items().get(0).withdrawnAt()).isNull();
    assertThat(included.items().get(1).withdrawnAt()).isEqualTo(first.withdrawnAt());
    // Every search shape hides it: binding, issuer, definition, statement list
    assertThat(listed(ReportFilter.builder().snapshotId(ASSET + "/snapshots/s1").build()))
        .isEmpty();
    assertThat(listed(ReportFilter.builder().issuer(ISSUER).build())).containsExactly(other);
    assertThat(listed(ReportFilter.builder().definition(CHECK, checkDigest, null).build()))
        .containsExactly(other);
    // AC-8: bytes, metadata and resolution keep working
    assertThat(store.find(digest)).isPresent();
    assertThat(store.isHeldUnder("https://r.test/1", digest)).isTrue();
    assertThat(store.withdrawnAt(digest)).contains(first.withdrawnAt());
    assertThat(store.versions("https://r.test/1", null, 10).refs())
        .extracting(ArtifactRef::withdrawnAt)
        .containsExactly(first.withdrawnAt());

    // AC-2: reinstated
    Withdrawals.Result reinstated = withdrawals.reinstate("alice", digest);
    assertThat(reinstated.changed()).isTrue();
    assertThat(reinstated.withdrawnAt()).isNull();
    assertThat(withdrawals.reinstate("alice", digest).changed()).isFalse();
    assertThat(listed(ReportFilter.builder().build())).containsExactly(other, digest);
    assertThat(rowsOf("artifact_withdrawal", digest)).isZero();
    assertThat(count("SELECT count(*) FROM report_statement WHERE withdrawn_at IS NOT NULL"))
        .isZero();
  }

  @Test
  void onlyTheFirstPublisherMayWithdrawAReportOrEvidence() throws IOException {
    Sha256 digest = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    // BOB stores the same bytes again: still ALICE's provenance
    report(BOB, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    assertThatThrownBy(() -> withdrawals.withdraw("bob", digest))
        .isInstanceOfSatisfying(
            Withdrawals.RefusedException.class,
            e ->
                assertThat(e.reason())
                    .isEqualTo(Withdrawals.RefusedException.Reason.NOT_PERMITTED));
    assertThat(store.withdrawnAt(digest)).isEmpty();

    Sha256 evidence = storeBlob(BOB, "evidence", null, "evidence " + UUID.randomUUID());
    assertThatThrownBy(() -> withdrawals.withdraw("alice", evidence))
        .isInstanceOf(Withdrawals.RefusedException.class);
    assertThat(withdrawals.withdraw("bob", evidence).changed()).isTrue();
    assertThatThrownBy(() -> withdrawals.reinstate("alice", evidence))
        .isInstanceOf(Withdrawals.RefusedException.class);
    assertThat(withdrawals.reinstate("bob", evidence).changed()).isTrue();
  }

  @Test
  void anOwnedDigestNeedsTheOwnerOfEveryIdAndFollowsAReassignment() throws Exception {
    // EC-2: the same bytes under two ids of different owners
    Sha256 method = storeBlob(ALICE, "method", "https://m.test/alice", "method bytes");
    storeBlob(BOB, "method", "https://m.test/bob", "method bytes");
    assertThatThrownBy(() -> withdrawals.withdraw("alice", method))
        .isInstanceOf(Withdrawals.RefusedException.class);
    assertThatThrownBy(() -> withdrawals.withdraw("bob", method))
        .isInstanceOf(Withdrawals.RefusedException.class);
    OwnershipAdmin admin = new OwnershipAdmin(pool, UUID::randomUUID);
    admin.reassignId("https://m.test/bob", "alice");
    assertThat(withdrawals.withdraw("alice", method).changed()).isTrue();
    // EC-4: the new owner of every id reinstates what the previous owner withdrew
    admin.reassignOwner("alice", "carol");
    assertThat(withdrawals.reinstate("carol", method).changed()).isTrue();
  }

  @Test
  void aPseudonymisedFirstPublisherMeansNobodyMayWithdrawButDeletionWorks() {
    Sha256 digest = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    new OwnershipAdmin(pool, UUID::randomUUID).pseudonymise("alice");
    // EC-3
    assertThatThrownBy(() -> withdrawals.withdraw("alice", digest))
        .isInstanceOf(Withdrawals.RefusedException.class);
    deletion.delete(digest, DeletionReason.PERSONAL_DATA, blobStore);
    assertThat(store.tombstone(digest)).isPresent();
  }

  @Test
  void anUnknownDigestIsNotFoundAndADeletedOneAnswersItsTombstone() {
    Sha256 unknown = Sha256.of(bytes("nothing"));
    assertThatThrownBy(() -> withdrawals.withdraw("alice", unknown))
        .isInstanceOfSatisfying(
            Withdrawals.RefusedException.class,
            e -> assertThat(e.reason()).isEqualTo(Withdrawals.RefusedException.Reason.NOT_FOUND));
    Sha256 digest = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    deletion.delete(digest, DeletionReason.COPYRIGHT, blobStore);
    assertThatThrownBy(() -> withdrawals.reinstate("alice", digest))
        .isInstanceOf(ArtifactDeletedException.class);
  }

  @Test
  void reSubmittingAWithdrawnDigestAnswersAsBeforeAndKeepsItWithdrawn() throws IOException {
    byte[] jws = reportBytes(key1, "https://r.test/1", "s1", passed("a"));
    Sha256 digest = report(ALICE, jws);
    withdrawals.withdraw("alice", digest);
    // AC-5: an identical re-ingest is unchanged
    assertThat(ingest.ingest(ALICE, jws, null).created()).isFalse();
    assertThat(store.withdrawnAt(digest)).isPresent();
    // An upload that adds a new id is stored (201) and stays withdrawn
    Sha256 method = storeBlob(ALICE, "method", "https://m.test/1", "method");
    withdrawals.withdraw("alice", method);
    StoreResult added =
        store.store(
            ALICE,
            new StoreRequest("method", "text/plain", "https://m.test/2", null),
            new ByteArrayInputStream(bytes("method")));
    assertThat(added.outcome()).isEqualTo(StoreResult.Outcome.ID_ADDED);
    assertThat(store.withdrawnAt(method)).isPresent();
  }

  @Test
  void equivocatingVariantsAreWithdrawnEachOnTheirOwnAndTheFlagStays() {
    // EC-1, AC-10
    Sha256 v1 = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    Sha256 v2 = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("b")));
    withdrawals.withdraw("alice", v1);
    List<ReportItem> items = search.page(ReportFilter.builder().build(), null, 10).items();
    assertThat(items).extracting(ReportItem::digest).containsExactly(v2);
    assertThat(items.get(0).equivocation()).isTrue();
    assertThat(records.find(v1).orElseThrow().equivocation()).isTrue();
    IssuerEntry entry = issuer();
    assertThat(entry.reportCount()).isEqualTo(1);
  }

  @Test
  void aWithdrawnProfileIsHiddenButStillAFilterAndAWithdrawnDefinitionIsRefusedInNewProfiles() {
    Sha256 profile = publishProfile(ALICE, "1");
    Sha256 report = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    withdrawals.withdraw("alice", profile);
    assertThat(listedProfiles(false)).isEmpty();
    List<ProfileItem> included =
        profiles.page(new ProfileFilter(null, null, null, true), null, 10).items();
    assertThat(included).extracting(ProfileItem::digest).containsExactly(profile);
    assertThat(included.get(0).withdrawnAt()).isNotNull();
    assertThat(
            profiles.page(new ProfileFilter(PURPOSE, CHECK, checkDigest, false), null, 10).items())
        .isEmpty();
    // AC-10: the profile filter still works
    assertThat(listed(ReportFilter.builder().profile(PROFILE, profile).build()))
        .containsExactly(report);
    // A cursor made with the other value is refused (AC-7)
    publishProfile(ALICE, "2");
    publishProfile(ALICE, "3");
    String next = profiles.page(new ProfileFilter(null, null, null, true), null, 1).next();
    assertThat(next).isNotNull();
    assertThatThrownBy(() -> profiles.page(new ProfileFilter(null, null, null, false), next, 1))
        .isInstanceOf(InvalidSearchCursorException.class);

    // AC-9: a new profile pinning a withdrawn definition
    Sha256 definition = new Sha256(checkDigest);
    withdrawals.withdraw("alice", definition);
    assertThatThrownBy(() -> publishProfile(ALICE, "4"))
        .isInstanceOfSatisfying(
            PublicationRejectedException.class,
            e -> {
              assertThat(e.reason())
                  .isEqualTo(PublicationRejectedException.Reason.DEFINITION_WITHDRAWN);
              assertThat(e.violations())
                  .extracting(v -> v.pointer())
                  .containsExactly("/requirements/0/statement/definition");
            });
    assertThat(store.digestOfVersion(PROFILE, "4")).isEmpty();
    // An identical re-publish of a stored profile is answered as before
    assertThat(
            publication
                .publishProfile(
                    ALICE,
                    bytes(
                        profile(
                            PROFILE,
                            "2",
                            PURPOSE,
                            List.of(requirement("r1", CHECK, checkDigest, "{}")))),
                    null)
                .stored())
        .isFalse();
    withdrawals.reinstate("alice", definition);
    assertThat(publishProfile(ALICE, "4")).isNotNull();
  }

  // --- legal deletion ---

  private IssuerEntry issuer() {
    return new IssuerDirectory(pool).page(IssuerFilter.all(), null, 10).entries().get(0);
  }

  @Test
  void deletingAReportErasesEveryTraceAndRecalculatesTheIssuerDirectory() throws SQLException {
    Sha256 early = report(ALICE, reportBytes(key1, "https://r.test/1", "s1", passed("a")));
    Sha256 variant = report(ALICE, reportBytes(key2, "https://r.test/1", "s1", passed("b")));
    Sha256 late = report(ALICE, reportBytes(key1, "https://r.test/2", "s2", passed("a")));
    withdrawals.withdraw("alice", variant);
    IssuerEntry before = issuer();
    assertThat(before.reportCount()).isEqualTo(2);
    assertThat(before.kids()).hasSize(2);
    assertThat(records.find(early).orElseThrow().equivocation()).isTrue();

    LegalDeletion.Outcome outcome = deletion.delete(variant, DeletionReason.COURT_ORDER, blobStore);
    Tombstone tombstone = outcome.tombstone();
    assertThat(outcome.alreadyDeleted()).isFalse();
    assertThat(tombstone.digest()).isEqualTo(variant);
    assertThat(tombstone.reason()).isEqualTo(DeletionReason.COURT_ORDER);
    assertThat(tombstone.type().specName()).isEqualTo("report");
    for (String table :
        List.of(
            "artifact",
            "artifact_id",
            "artifact_provenance",
            "artifact_id_provenance",
            "artifact_withdrawal",
            "report",
            "report_entry",
            "report_statement")) {
      assertThat(rowsOf(table, variant)).as(table).isZero();
    }
    // AC-13: the other variant is no longer an equivocation; key 2 is gone
    assertThat(records.find(early).orElseThrow().equivocation()).isFalse();
    IssuerEntry after = issuer();
    assertThat(after.reportCount()).isEqualTo(2);
    assertThat(after.kids())
        .extracting(KidUse::kid)
        .containsExactly("https://issuer-a.test/keys/1");
    assertThat(after.firstReportAt()).isEqualTo(before.firstReportAt());

    // The report id keeps its other digest, so it stays held
    assertThat(store.isHeldUnder("https://r.test/1", early)).isTrue();
    deletion.delete(late, DeletionReason.OTHER, blobStore);
    assertThat(issuer().reportCount()).isEqualTo(1);
    assertThat(issuer().lastReportAt()).isEqualTo(issuer().firstReportAt());
    // A report id without any digest is erased
    assertThat(count("SELECT count(*) FROM held_id WHERE id = 'https://r.test/2'")).isZero();
    // EC-9: the issuer's only report left is deleted
    deletion.delete(early, DeletionReason.OTHER, blobStore);
    assertThat(new IssuerDirectory(pool).page(IssuerFilter.all(), null, 10).entries()).isEmpty();
    assertThat(count("SELECT count(*) FROM issuer_kid")).isZero();
    assertThat(count("SELECT count(*) FROM held_id WHERE artifact_type = 'report'")).isZero();
  }

  @Test
  void aDeletedDigestIsRefusedOnEveryStoreUntilTheDeletionIsLifted() throws IOException {
    byte[] jws = reportBytes(key1, "https://r.test/1", "s1", passed("a"));
    Sha256 digest = report(ALICE, jws);
    withdrawals.withdraw("alice", digest);
    deletion.delete(digest, DeletionReason.ILLEGAL_CONTENT, blobStore);
    // AC-16: whatever the request names
    assertThatThrownBy(() -> ingest.ingest(ALICE, jws, null))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> {
              assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.ARTIFACT_DELETED);
              assertThat(e.tombstone()).isNotNull();
            });
    assertThatThrownBy(() ->
            store.store(
                BOB,
                new StoreRequest("method", "text/plain", "https://m.test/x", null),
                new ByteArrayInputStream(jws)))
        .isInstanceOf(StoreRejectedException.class);
    assertThat(store.find(digest)).isEmpty();

    // AC-18, EC-5: lifted, stored again, not withdrawn
    assertThat(deletion.lift(digest).digest()).isEqualTo(digest);
    assertThat(store.tombstone(digest)).isEmpty();
    assertThat(ingest.ingest(ALICE, jws, null).created()).isTrue();
    assertThat(store.withdrawnAt(digest)).isEmpty();
    // AC-19: not deleted any more
    assertThatThrownBy(() -> deletion.lift(digest))
        .isInstanceOf(LegalDeletion.RefusedException.class);
  }

  @Test
  void deletingADefinitionFreesItsVersionAndKeepsTheOwnedId() throws Exception {
    Sha256 profile = publishProfile(ALICE, "1");
    Sha256 definition = new Sha256(checkDigest);
    deletion.delete(definition, DeletionReason.COPYRIGHT, blobStore);
    // EC-6: the profile stays; a new profile pinning the definition is unresolved
    assertThat(store.find(profile)).isPresent();
    assertThatThrownBy(() -> publishProfile(ALICE, "2"))
        .isInstanceOfSatisfying(
            PublicationRejectedException.class,
            e ->
                assertThat(e.reason())
                    .isEqualTo(PublicationRejectedException.Reason.UNRESOLVED_DEFINITION));
    // AC-13, EC-10: the version is free, the id stays with its owner
    assertThat(store.digestOfVersion(CHECK, "1")).isEmpty();
    assertThat(store.versions(CHECK, null, 10).refs()).isEmpty();
    assertThat(
            count(
                "SELECT count(*) FROM held_id WHERE id = '" + CHECK + "' AND owner_sub = 'alice'"))
        .isEqualTo(1);
    assertThatThrownBy(
            () -> publication.publishDefinition(BOB, bytes(definition(CHECK, "9")), null))
        .isInstanceOf(StoreRejectedException.class);
    assertThat(
            publication
                .publishDefinition(ALICE, bytes(definition(CHECK, "1") + " "), null)
                .stored())
        .isTrue();
    // Deleting a profile erases its search rows
    deletion.delete(profile, DeletionReason.OTHER, blobStore);
    for (String table :
        List.of(
            "profile_entry", "profile_requirement", "profile_definition", "published_version")) {
      assertThat(rowsOf(table, profile)).as(table).isZero();
    }
    assertThatThrownBy(() -> listed(ReportFilter.builder().profile(PROFILE, profile).build()))
        .isInstanceOf(ArtifactDeletedException.class);
    assertThatThrownBy(() ->
            listed(ReportFilter.builder().profile(PROFILE, Sha256.of(bytes("unknown"))).build()))
        .isInstanceOf(ProfileNotFoundException.class);
  }

  @Test
  void deletingEvidenceRemovesTheFileAndARepeatedRunKeepsTheFirstTombstone() throws IOException {
    Sha256 evidence = storeBlob(BOB, "evidence", null, "evidence " + UUID.randomUUID());
    Path file = blobs.resolve("sha256").resolve(evidence.hex());
    assertThat(file).exists();
    Tombstone first =
        deletion.delete(evidence, DeletionReason.PERSONAL_DATA, blobStore).tombstone();
    assertThat(file).doesNotExist();
    LegalDeletion.Outcome again = deletion.delete(evidence, DeletionReason.OTHER, blobStore);
    assertThat(again.alreadyDeleted()).isTrue();
    assertThat(again.tombstone()).isEqualTo(first);
    // AC-14: an unknown digest
    assertThatThrownBy(
            () -> deletion.delete(Sha256.of(bytes("unknown")), DeletionReason.OTHER, blobStore))
        .isInstanceOf(LegalDeletion.RefusedException.class);
  }

  @Test
  void aFailingBlobStoreLeavesTheTombstoneAndARepeatedRunCompletesTheDeletion() throws Exception {
    Sha256 method = storeBlob(ALICE, "method", "https://m.test/1", "method " + UUID.randomUUID());
    Path file = blobs.resolve("sha256").resolve(method.hex());
    BlobStore failing = new FailingDelete(blobStore);
    // AC-17
    assertThatThrownBy(() -> deletion.delete(method, DeletionReason.COPYRIGHT, failing))
        .isInstanceOfSatisfying(
            LegalDeletion.BytesNotRemovedException.class,
            e -> assertThat(e.tombstone().digest()).isEqualTo(method));
    assertThat(store.tombstone(method)).isPresent();
    assertThat(store.find(method)).isEmpty();
    assertThat(file).exists();
    assertThatThrownBy(() ->
            store.store(
                ALICE,
                new StoreRequest("method", "text/plain", "https://m.test/1", null),
                Files.newInputStream(file)))
        .isInstanceOf(StoreRejectedException.class);
    assertThat(deletion.delete(method, DeletionReason.OTHER, blobStore).alreadyDeleted()).isTrue();
    assertThat(file).doesNotExist();
    assertThat(store.tombstone(method).orElseThrow().reason()).isEqualTo(DeletionReason.COPYRIGHT);
  }

  /** A blob store whose delete fails. */
  private record FailingDelete(BlobStore delegate) implements BlobStore {
    @Override
    public PutOutcome put(Sha256 digest, Path source, long size) {
      return delegate.put(digest, source, size);
    }

    @Override
    public java.io.InputStream open(Sha256 digest) {
      return delegate.open(digest);
    }

    @Override
    public boolean exists(Sha256 digest) {
      return delegate.exists(digest);
    }

    @Override
    public void delete(Sha256 digest) {
      throw new BlobStoreUnavailableException("S3 error AccessDenied (HTTP 403)", true, null);
    }

    @Override
    public void checkAccess() {
      delegate.checkAccess();
    }

    @Override
    public String kind() {
      return delegate.kind();
    }
  }
}
