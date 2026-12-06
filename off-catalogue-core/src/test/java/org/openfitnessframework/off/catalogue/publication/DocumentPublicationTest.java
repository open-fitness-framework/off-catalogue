package org.openfitnessframework.off.catalogue.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.catalogue.publication.Documents.ACCURACY;
import static org.openfitnessframework.off.catalogue.publication.Documents.PROFILE;
import static org.openfitnessframework.off.catalogue.publication.Documents.PURPOSE;
import static org.openfitnessframework.off.catalogue.publication.Documents.SMOKE;
import static org.openfitnessframework.off.catalogue.publication.Documents.accuracyRequirement;
import static org.openfitnessframework.off.catalogue.publication.Documents.bytes;
import static org.openfitnessframework.off.catalogue.publication.Documents.decimal;
import static org.openfitnessframework.off.catalogue.publication.Documents.measurement;
import static org.openfitnessframework.off.catalogue.publication.Documents.pin;
import static org.openfitnessframework.off.catalogue.publication.Documents.profile;
import static org.openfitnessframework.off.catalogue.publication.Documents.smokeRequirement;
import static org.openfitnessframework.off.catalogue.publication.Documents.test;

import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.ownership.Publisher;
import org.openfitnessframework.off.catalogue.publication.PublicationRejectedException.Reason;
import org.openfitnessframework.off.catalogue.store.ArtifactRef;
import org.openfitnessframework.off.catalogue.store.ArtifactStore;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import org.openfitnessframework.off.catalogue.store.DocumentSummary;
import org.openfitnessframework.off.catalogue.store.FileBlobStore;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.StoreRejectedException;
import org.openfitnessframework.off.catalogue.store.StoreRequest;
import org.openfitnessframework.off.catalogue.store.TestDatabase;

/** PROJ-6: publication of definitions and profiles with off-core checks and immutable versions. */
class DocumentPublicationTest {

  private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");
  private static final Publisher ALICE = new Publisher("alice-sub", "Alice Labs");
  private static final Publisher BOB = new Publisher("bob-sub", null);

  private static TestDatabase postgres;

  @TempDir Path blobs;
  @TempDir Path temp;

  private HikariDataSource pool;
  private ArtifactStore store;
  private DocumentPublication publication;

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
    store =
        new ArtifactStore(pool, new FileBlobStore(blobs), Clock.fixed(NOW, ZoneOffset.UTC), temp);
    publication = new DocumentPublication(store);
  }

  @AfterEach
  void tearDown() {
    pool.close();
  }

  private PublicationResult definition(String document) {
    return publication.publishDefinition(ALICE, bytes(document), null);
  }

  private PublicationResult profileOf(Publisher publisher, String document) {
    return publication.publishProfile(publisher, bytes(document), null);
  }

  private long count(String sql) throws SQLException {
    try (Connection c = pool.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private long artifacts() throws SQLException {
    return count("SELECT count(*) FROM artifact");
  }

  private static PublicationRejectedException rejected(Runnable call) {
    try {
      call.run();
    } catch (PublicationRejectedException e) {
      return e;
    }
    throw new AssertionError("not rejected");
  }

  private static List<String> codes(PublicationRejectedException e) {
    return e.violations().stream().map(PublicationViolation::code).toList();
  }

  private static List<String> pointers(PublicationRejectedException e) {
    return e.violations().stream().map(PublicationViolation::pointer).toList();
  }

  private String twoDefinitionsProfile(String version) {
    String accuracy = measurement(ACCURACY, "1.0");
    String smoke = test(SMOKE, "1.0");
    definition(accuracy);
    definition(smoke);
    return profile(
        PROFILE,
        version,
        accuracyRequirement(
                "accuracy", pin(ACCURACY, accuracy), "{\"dataset\":\"cases\"}", decimal("90"))
            + ","
            + smokeRequirement("smoke", pin(SMOKE, smoke)));
  }

  // --- definitions ---

  @Test
  void storesADefinitionExactlyAsReceivedWithItsSummary() throws SQLException, IOException {
    String document = measurement(ACCURACY, "1.0");
    PublicationResult result = definition(document);

    assertThat(result.stored()).isTrue();
    assertThat(result.digest()).isEqualTo(Sha256.of(bytes(document)));
    assertThat(result.summary())
        .isEqualTo(DocumentSummary.definition(ACCURACY, "1.0", "Accuracy", "measurement"));
    var artifact = store.find(result.digest()).orElseThrow();
    assertThat(artifact.type()).isEqualTo(ArtifactType.DEFINITION);
    assertThat(artifact.mediaType()).isEqualTo("application/json");
    try (var in = store.open(artifact)) {
      assertThat(in.readAllBytes()).isEqualTo(bytes(document));
    }
    assertThat(store.isHeldUnder(ACCURACY, result.digest())).isTrue();
    assertThat(store.summary(result.digest())).contains(result.summary());
    assertThat(store.digestOfVersion(ACCURACY, "1.0")).contains(result.digest());
  }

  @Test
  void theSameBytesAgainChangeNothing() throws SQLException {
    String document = measurement(ACCURACY, "1.0");
    definition(document);
    long before = artifacts();

    PublicationResult again = definition(document);

    assertThat(again.stored()).isFalse();
    assertThat(artifacts()).isEqualTo(before);
  }

  @Test
  void refusesADefinitionOffCoreRefuses() throws SQLException {
    String document = measurement(ACCURACY, "1.0").replace("\"kind\":\"measurement\",", "");

    PublicationRejectedException e = rejected(() -> definition(document));

    assertThat(e.reason()).isEqualTo(Reason.INVALID_DEFINITION);
    assertThat(codes(e)).contains("MISSING_MEMBER");
    assertThat(artifacts()).isZero();
  }

  @Test
  void refusesAnExternalSchemaReferenceWithAPointerIntoTheDocument() throws SQLException {
    PublicationRejectedException e = rejected(() -> definition(Documents.externalRef(ACCURACY)));

    assertThat(e.reason()).isEqualTo(Reason.INVALID_DEFINITION);
    assertThat(codes(e)).contains("UNRESOLVABLE_SCHEMA_REFERENCE");
    assertThat(pointers(e)).allSatisfy(p -> assertThat(p).startsWith("/parameterSchema"));
    assertThat(artifacts()).isZero();
  }

  @Test
  void refusesAProfileSentAsDefinitionAndTheOtherWayRound() {
    String smoke = test(SMOKE, "1.0");
    String profile = profile(PROFILE, "1", smokeRequirement("smoke", pin(SMOKE, smoke)));

    assertThat(codes(rejected(() -> definition(profile)))).contains("INVALID_ENUM_VALUE");
    assertThat(codes(rejected(() -> profileOf(ALICE, smoke)))).contains("INVALID_ENUM_VALUE");
  }

  @Test
  void refusesStrictJsonViolations() {
    String document = measurement(ACCURACY, "1.0");
    String duplicate = document.replace("{\"specVersion\"", "{\"name\":\"x\",\"specVersion\"");
    String bom = "﻿" + document;
    String trailingComma = document.substring(0, document.length() - 1) + ",}";

    for (String bad : List.of(duplicate, bom, trailingComma)) {
      assertThat(rejected(() -> definition(bad)).reason()).isEqualTo(Reason.INVALID_DEFINITION);
    }
  }

  @Test
  void refusesADigestMismatch() throws SQLException {
    PublicationRejectedException e =
        rejected(() ->
            publication.publishDefinition(
                ALICE, bytes(measurement(ACCURACY, "1.0")), "0".repeat(64)));

    assertThat(e.reason()).isEqualTo(Reason.DIGEST_MISMATCH);
    assertThat(e.violations()).isEmpty();
    assertThat(artifacts()).isZero();
  }

  @Test
  void acceptsTheExpectedDigest() {
    String document = measurement(ACCURACY, "1.0");
    String hex = Sha256.of(bytes(document)).hex();

    assertThat(publication.publishDefinition(ALICE, bytes(document), hex).stored()).isTrue();
  }

  @Test
  void refusesAVersionLongerThan255Characters() throws SQLException {
    PublicationRejectedException e =
        rejected(() -> definition(measurement(ACCURACY, "v".repeat(256))));

    assertThat(e.reason()).isEqualTo(Reason.VERSION_TOO_LONG);
    assertThat(pointers(e)).containsExactly("/version");
    assertThat(artifacts()).isZero();
    assertThat(definition(measurement(ACCURACY, "v".repeat(255))).stored()).isTrue();
  }

  @Test
  void refusesAnIdLongerThan2048Characters() throws SQLException {
    String id = "https://example.org/" + "a".repeat(2029);
    assertThat(id).hasSize(2049);

    PublicationRejectedException e = rejected(() -> definition(measurement(id, "1")));

    assertThat(e.reason()).isEqualTo(Reason.ID_NOT_ACCEPTED);
    assertThat(pointers(e)).containsExactly("/id");
    assertThat(artifacts()).isZero();
    assertThat(definition(measurement(id.substring(1), "1")).stored()).isTrue();
  }

  // --- versions and ownership ---

  @Test
  void aTakenVersionRefusesOtherBytesEvenIfOnlyTheFormattingDiffers() throws SQLException {
    String document = measurement(ACCURACY, "1.0");
    definition(document);
    long before = artifacts();

    assertThatThrownBy(() -> definition(document + "\n"))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.VERSION_TAKEN));
    assertThat(artifacts()).isEqualTo(before);
  }

  @Test
  void versionsAreComparedAsExactStrings() {
    definition(measurement(ACCURACY, "1.0"));

    assertThat(definition(measurement(ACCURACY, "1.0.0")).stored()).isTrue();
    assertThat(definition(measurement(ACCURACY, "1.0 ")).stored()).isTrue();
  }

  @Test
  void aNewVersionIsANewDigestUnderTheSameId() {
    PublicationResult first = definition(measurement(ACCURACY, "1.0"));
    PublicationResult second = definition(measurement(ACCURACY, "2.0"));

    assertThat(second.stored()).isTrue();
    assertThat(second.digest()).isNotEqualTo(first.digest());
    List<ArtifactRef> refs = store.versions(ACCURACY, null, 10).refs();
    assertThat(refs).extracting(ArtifactRef::version).containsExactlyInAnyOrder("1.0", "2.0");
  }

  @Test
  void anotherPublishersIdIsRefusedAlsoForIdenticalBytes() {
    String document = measurement(ACCURACY, "1.0");
    definition(document);

    for (String bytes : List.of(document, measurement(ACCURACY, "2.0"))) {
      assertThatThrownBy(() -> publication.publishDefinition(BOB, bytes(bytes), null))
          .isInstanceOfSatisfying(
              StoreRejectedException.class,
              e ->
                  assertThat(e.reason())
                      .isEqualTo(StoreRejectedException.Reason.ID_OWNED_BY_ANOTHER_PUBLISHER));
    }
  }

  @Test
  void anIdOfAnotherTypeIsRefused() {
    String smoke = test(SMOKE, "1.0");
    definition(smoke);
    String profile = profile(SMOKE, "1", smokeRequirement("smoke", pin(SMOKE, smoke)));

    assertThatThrownBy(() -> profileOf(ALICE, profile))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e ->
                assertThat(e.reason())
                    .isEqualTo(StoreRejectedException.Reason.CONFLICTING_ID_TYPE));
  }

  @Test
  void ofTwoDocumentsWithTheSameNewVersionExactlyOneIsStored() throws Exception {
    for (int round = 0; round < 5; round++) {
      String id = ACCURACY + "/race-" + round;
      List<String> documents =
          List.of(measurement(id, "1.0"), measurement(id, "1.0").replace("Accuracy", "Other"));
      CountDownLatch start = new CountDownLatch(1);
      ExecutorService executor = Executors.newFixedThreadPool(2);
      try {
        List<Future<String>> results = new ArrayList<>();
        for (String document : documents) {
          Callable<String> call =
              () -> {
                start.await();
                try {
                  definition(document);
                  return "stored";
                } catch (StoreRejectedException e) {
                  return e.reason().name();
                }
              };
          results.add(executor.submit(call));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> result : results) {
          outcomes.add(result.get());
        }
        assertThat(outcomes).containsExactlyInAnyOrder("stored", "VERSION_TAKEN");
      } finally {
        executor.shutdownNow();
      }
      assertThat(count("SELECT count(*) FROM published_version WHERE id = '" + id + "'"))
          .isEqualTo(1);
      assertThat(count("SELECT count(*) FROM artifact_id WHERE id = '" + id + "'")).isEqualTo(1);
    }
  }

  // --- profiles ---

  @Test
  void storesAProfileWhoseRequirementsFitTheirDefinitions() throws SQLException {
    String document = twoDefinitionsProfile("1");

    PublicationResult result = profileOf(ALICE, document);

    assertThat(result.stored()).isTrue();
    assertThat(result.summary())
        .isEqualTo(DocumentSummary.profile(PROFILE, "1", "Triage", PURPOSE));
    assertThat(store.find(result.digest()).orElseThrow().type()).isEqualTo(ArtifactType.PROFILE);
    assertThat(store.summary(result.digest())).contains(result.summary());
    assertThat(profileOf(ALICE, document).stored()).isFalse();
  }

  @Test
  void severalRequirementsMayPinTheSameDefinition() {
    String accuracy = measurement(ACCURACY, "1.0");
    definition(accuracy);
    String document =
        profile(
            PROFILE,
            "1",
            accuracyRequirement("a", pin(ACCURACY, accuracy), "{\"dataset\":\"x\"}", decimal("1"))
                + ","
                + accuracyRequirement(
                    "b", pin(ACCURACY, accuracy), "{\"dataset\":\"y\"}", decimal("2")));

    assertThat(profileOf(ALICE, document).stored()).isTrue();
  }

  @Test
  void anExpectedValueOutsideTheRangeIsAccepted() {
    String accuracy = measurement(ACCURACY, "1.0");
    definition(accuracy);
    String document =
        profile(
            PROFILE,
            "1",
            accuracyRequirement(
                "a", pin(ACCURACY, accuracy), "{\"dataset\":\"x\"}", decimal("150")));

    assertThat(profileOf(ALICE, document).stored()).isTrue();
  }

  @Test
  void refusesPinsTheCatalogueDoesNotHoldWithThatIdAndDigest() throws SQLException {
    String accuracy = measurement(ACCURACY, "1.0");
    String smoke = test(SMOKE, "1.0");
    definition(accuracy);
    definition(smoke);
    // A profile held under its own id, pinned as if it were a definition
    String other = profile(PROFILE + "/other", "1", smokeRequirement("s", pin(SMOKE, smoke)));
    profileOf(ALICE, other);
    String unknown = measurement(ACCURACY, "9.9");
    long before = artifacts();
    String document =
        profile(
            PROFILE,
            "1",
            String.join(
                ",",
                accuracyRequirement("ok", pin(ACCURACY, accuracy), "{\"dataset\":\"x\"}", "{}")
                    .replace("{}}}", decimal("1") + "}}"),
                smokeRequirement("unknown-version", pin(ACCURACY, unknown)),
                smokeRequirement("other-id", pin(SMOKE, accuracy)),
                smokeRequirement("other-type", pin(PROFILE + "/other", other)),
                smokeRequirement("never", pin("https://example.org/nothing", smoke))));

    PublicationRejectedException e = rejected(() -> profileOf(ALICE, document));

    assertThat(e.reason()).isEqualTo(Reason.UNRESOLVED_DEFINITION);
    assertThat(codes(e)).containsOnly("UNRESOLVED_DEFINITION");
    assertThat(pointers(e))
        .containsExactly(
            "/requirements/1/statement/definition",
            "/requirements/2/statement/definition",
            "/requirements/3/statement/definition",
            "/requirements/4/statement/definition");
    assertThat(artifacts()).isEqualTo(before);
  }

  @Test
  void refusesRequirementsThatDoNotFitTheirDefinitions() throws SQLException {
    String accuracy = measurement(ACCURACY, "1.0");
    String smoke = test(SMOKE, "1.0");
    definition(accuracy);
    definition(smoke);
    long before = artifacts();
    String document =
        profile(
            PROFILE,
            "1",
            String.join(
                ",",
                accuracyRequirement("schema", pin(ACCURACY, accuracy), "{}", decimal("1")),
                accuracyRequirement(
                    "type",
                    pin(ACCURACY, accuracy),
                    "{\"dataset\":\"x\"}",
                    "{\"type\":\"integer\",\"value\":\"1\",\"unit\":\"" + Documents.UNIT + "\"}"),
                accuracyRequirement(
                    "unit",
                    pin(ACCURACY, accuracy),
                    "{\"dataset\":\"x\"}",
                    "{\"type\":\"decimal\",\"value\":\"1\","
                        + "\"unit\":\"http://qudt.org/vocab/unit/NUM\"}"),
                smokeRequirement("fine", pin(SMOKE, smoke))));

    PublicationRejectedException e = rejected(() -> profileOf(ALICE, document));

    assertThat(e.reason()).isEqualTo(Reason.INVALID_PROFILE);
    assertThat(e.violations())
        .extracting(PublicationViolation::code, v -> v.pointer().substring(0, 16))
        .contains(
            org.assertj.core.groups.Tuple.tuple("SCHEMA_VIOLATION", "/requirements/0/"),
            org.assertj.core.groups.Tuple.tuple("VALUE_TYPE_MISMATCH", "/requirements/1/"),
            org.assertj.core.groups.Tuple.tuple("UNIT_MISMATCH", "/requirements/2/"));
    assertThat(pointers(e)).noneMatch(p -> p.startsWith("/requirements/3"));
    assertThat(artifacts()).isEqualTo(before);
  }

  @Test
  void refusesAProfileStructureOffCoreRefuses() {
    String smoke = test(SMOKE, "1.0");
    definition(smoke);
    String twice =
        profile(
            PROFILE,
            "1",
            smokeRequirement("same", pin(SMOKE, smoke))
                + ","
                + smokeRequirement("same", pin(SMOKE, smoke)));
    String noPurpose =
        profile(PROFILE, "1", smokeRequirement("s", pin(SMOKE, smoke)))
            .replaceAll("\"purpose\":\\{[^}]*\\},", "");
    String extension =
        profile(PROFILE, "1", smokeRequirement("s", pin(SMOKE, smoke)))
            .replace("\"name\":", "\"x-extra\":1,\"name\":");

    assertThat(codes(rejected(() -> profileOf(ALICE, twice)))).contains("DUPLICATE_LOCAL_ID");
    assertThat(codes(rejected(() -> profileOf(ALICE, noPurpose)))).contains("MISSING_MEMBER");
    assertThat(rejected(() -> profileOf(ALICE, extension)).reason())
        .isEqualTo(Reason.INVALID_PROFILE);
  }

  @Test
  void ownershipAndTakenVersionComeBeforeThePinnedDefinitions() {
    String document = twoDefinitionsProfile("1");
    profileOf(ALICE, document);
    String unresolved =
        profile(PROFILE, "1", smokeRequirement("s", pin("https://example.org/none", "x")));

    assertThatThrownBy(() -> profileOf(BOB, unresolved))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e ->
                assertThat(e.reason())
                    .isEqualTo(StoreRejectedException.Reason.ID_OWNED_BY_ANOTHER_PUBLISHER));
    assertThatThrownBy(() -> profileOf(ALICE, unresolved))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.VERSION_TAKEN));
  }

  @Test
  void aNewDefinitionVersionLeavesTheProfileUnaffected() {
    String document = twoDefinitionsProfile("1");
    PublicationResult profile = profileOf(ALICE, document);

    definition(measurement(ACCURACY, "2.0"));

    assertThat(store.find(profile.digest())).isPresent();
    assertThat(profileOf(ALICE, document).stored()).isFalse();
  }

  // --- store rules for summaries ---

  @Test
  void theStoreRefusesASummaryThatDoesNotFitTheRequest() {
    DocumentSummary summary = DocumentSummary.definition(ACCURACY, "1", "A", "test");
    byte[] content = bytes(test(ACCURACY, "1"));

    for (StoreRequest request :
        List.of(
            new StoreRequest("profile", "application/json", ACCURACY, null, summary),
            new StoreRequest("definition", "application/json", SMOKE, null, summary),
            new StoreRequest(
                "definition",
                "application/json",
                ACCURACY,
                null,
                DocumentSummary.definition(ACCURACY, "", "A", "test")))) {
      assertThatThrownBy(() -> store.store(ALICE, request, new ByteArrayInputStream(content)))
          .isInstanceOfSatisfying(
              StoreRejectedException.class,
              e ->
                  assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.INVALID_DOCUMENT));
    }
  }

  @Test
  void theStoreRefusesASecondSummaryForTheSameDigest() throws IOException {
    byte[] content = bytes(test(ACCURACY, "1"));
    store.store(
        ALICE,
        new StoreRequest(
            "definition",
            "application/json",
            ACCURACY,
            null,
            DocumentSummary.definition(ACCURACY, "1", "A", "test")),
        new ByteArrayInputStream(content));

    assertThatThrownBy(() ->
            store.store(
                ALICE,
                new StoreRequest(
                    "definition",
                    "application/json",
                    ACCURACY,
                    null,
                    DocumentSummary.definition(ACCURACY, "2", "A", "test")),
                new ByteArrayInputStream(content)))
        .isInstanceOfSatisfying(
            StoreRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(StoreRejectedException.Reason.INVALID_DOCUMENT));
  }

  @Test
  void summariesCheckTheirComponents() {
    assertThatThrownBy(
            () -> new DocumentSummary(ArtifactType.DEFINITION, "a:b", "1", "n", null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new DocumentSummary(ArtifactType.DEFINITION, "a:b", "1", "n", "test", "p:q"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DocumentSummary(ArtifactType.PROFILE, "a:b", "1", "n", null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new DocumentSummary(ArtifactType.PROFILE, "a:b", "1", "n", "test", "p:q"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DocumentSummary(ArtifactType.SCHEMA, "a:b", "1", "n", null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
