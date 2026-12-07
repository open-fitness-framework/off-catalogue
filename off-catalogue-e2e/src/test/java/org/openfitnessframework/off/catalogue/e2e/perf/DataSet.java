package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The data set of a run (AC-4), generated from the seed: definitions, profiles and signed reports,
 * and which of them are withdrawn or deleted. Every value is a function of the seed and the slot,
 * so that workers generate slots in any order and the measurements draw values without keeping the
 * data set in memory.
 *
 * <p>Statements are grouped into themes of 100 (5 definitions × 20 parameter values). An asset and
 * every profile belong to one theme; a report carries 10 distinct statements of its asset's theme,
 * a profile 50, so that a requirements search with a profile of the snapshot's theme finds reports
 * (EC-5).
 */
final class DataSet {

  /** The publisher of every seeded document (gateway sub and label). */
  static final String PUBLISHER_SUB = "perf-publisher";

  static final String PUBLISHER_LABEL = "Performance run";

  /** The storage time of the first definition. */
  static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  /** The storage time of slot 0; slot j is stored {@code j × 5 s} later. */
  static final Instant REPORTS_START = Instant.parse("2026-01-02T00:00:00Z");

  /** The reason categories of the deletions, in turn. */
  static final List<String> REASONS =
      List.of("personal-data", "copyright", "illegal-content", "court-order", "other");

  private static final String METHOD_DIGEST =
      "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d";

  private final PerfConfig config;
  private final IntFunction<String> issuerUris;
  private final String[] definitionDigests;
  private final TestReports.IssuerKey[] keys;
  private final StatementKeys[] statementKeys;

  /**
   * Creates the data set.
   *
   * @param config the sizes
   * @param issuerUris the URI of issuer i
   */
  DataSet(PerfConfig config, IntFunction<String> issuerUris) {
    this.config = Objects.requireNonNull(config, "config");
    this.issuerUris = Objects.requireNonNull(issuerUris, "issuerUris");
    this.definitionDigests = new String[config.definitions()];
    for (int d = 0; d < definitionDigests.length; d++) {
      definitionDigests[d] = SearchFixtures.digest(definitionDocument(d));
    }
    this.keys = new TestReports.IssuerKey[config.issuers()];
    this.statementKeys = new StatementKeys[config.definitions() * PerfConfig.LEVELS];
    for (int i = 0; i < statementKeys.length; i++) {
      IndexedStatement st = statement(i);
      statementKeys[i] =
          new StatementKeys(
              st, st.statementKey(), st.refKey(), st.definitionKey(), st.parametersKey());
    }
    for (int i = 0; i < keys.length; i++) {
      key(i);
    }
  }

  /** The issuer URIs of the full data set: never fetched, the rows are seeded. */
  static String seededIssuer(int i) {
    return "https://issuer-" + i + ".perf.example/jwks";
  }

  PerfConfig config() {
    return config;
  }

  // --- definitions and statements ---

  static String definitionId(int d) {
    return "https://defs.perf.example/d/" + d;
  }

  String definitionDocument(int d) {
    return SearchFixtures.definition(definitionId(d), "1");
  }

  String definitionDigest(int d) {
    return definitionDigests[d];
  }

  Instant definitionStoredAt(int d) {
    return START.plusSeconds(d);
  }

  /** The parameters of a statement, already in JCS form. */
  static String parameters(int statement) {
    return "{\"level\":" + (statement % PerfConfig.LEVELS) + "}";
  }

  static int definitionOf(int statement) {
    return statement / PerfConfig.LEVELS;
  }

  /** A statement as the OFC indexes it. */
  IndexedStatement statement(int s) {
    int d = definitionOf(s);
    return new IndexedStatement(
        definitionId(d), Sha256.ALGORITHM, definitionDigest(d), parameters(s));
  }

  /** The index keys of a statement, computed once with the OFC's own key functions. */
  record StatementKeys(
      IndexedStatement statement,
      String statementKey,
      String refKey,
      String definitionKey,
      String parametersKey) {}

  StatementKeys keys(int s) {
    return Objects.requireNonNull(statementKeys[s]);
  }

  /** The 100 statements of a theme start here. */
  static int themeStart(int theme) {
    return theme * PerfConfig.DEFINITIONS_PER_THEME * PerfConfig.LEVELS;
  }

  private static int[] distinct(SplittableRandom random, int theme, int count) {
    int size = PerfConfig.DEFINITIONS_PER_THEME * PerfConfig.LEVELS;
    int[] all = new int[size];
    for (int i = 0; i < size; i++) {
      all[i] = themeStart(theme) + i;
    }
    for (int i = 0; i < count; i++) {
      int k = i + random.nextInt(size - i);
      int t = all[i];
      all[i] = all[k];
      all[k] = t;
    }
    int[] chosen = new int[count];
    System.arraycopy(all, 0, chosen, 0, count);
    return chosen;
  }

  private SplittableRandom random(String kind, long index) {
    long mixed = config.seed() * 0x9E3779B97F4A7C15L + kind.hashCode() * 0xBF58476D1CE4E5B9L;
    return new SplittableRandom(mixed ^ (index * 0x94D049BB133111EBL + index));
  }

  // --- profiles ---

  /** A profile of the data set. */
  @SuppressWarnings("ArrayRecordComponent") // never compared; kept as int[] for 1M slots
  record Profile(
      int index,
      String id,
      String purpose,
      int theme,
      int[] statements,
      String document,
      String digest,
      boolean withdrawn,
      Instant storedAt) {

    byte[] bytes() {
      return document.getBytes(StandardCharsets.UTF_8);
    }
  }

  static String profileId(int i) {
    return "https://profiles.perf.example/p/" + i;
  }

  static String purpose(int p) {
    return "https://purposes.perf.example/" + p;
  }

  /** Profile i: theme {@code i % themes}; a tenth withdrawn, one per theme and tenth. */
  Profile profile(int i) {
    int theme = i % config.themes();
    int[] statements = distinct(random("profile", i), theme, PerfConfig.REQUIREMENTS_PER_PROFILE);
    List<String> requirements = new ArrayList<>();
    for (int r = 0; r < statements.length; r++) {
      int s = statements[r];
      int d = definitionOf(s);
      requirements.add(
          SearchFixtures.requirement("q" + r, definitionId(d), definitionDigest(d), parameters(s)));
    }
    String purpose = purpose(i % config.purposes());
    String document = SearchFixtures.profile(profileId(i), "1", purpose, requirements);
    boolean withdrawn = (i + i / config.themes()) % 10 == 3;
    return new Profile(
        i,
        profileId(i),
        purpose,
        theme,
        statements,
        document,
        SearchFixtures.digest(document),
        withdrawn,
        START.plus(Duration.ofHours(1)).plusSeconds(i));
  }

  /** A profile of a theme that is not withdrawn. */
  int activeProfileOf(int theme, SplittableRandom random) {
    int perTheme = config.profiles() / config.themes();
    while (true) {
      int i = theme + config.themes() * random.nextInt(perTheme);
      if ((i + i / config.themes()) % 10 != 3) {
        return i;
      }
    }
  }

  // --- subjects ---

  /** The subject binding of a snapshot. */
  record Subject(
      int snapshot,
      int asset,
      String assetId,
      String representationId,
      String snapshotId,
      String digestKind,
      String digest,
      int theme) {}

  Subject subject(int snapshot) {
    boolean big = snapshot == config.bigSnapshot();
    int asset = big ? 0 : snapshot / config.snapshotsPerAsset();
    int representation = big ? 0 : snapshot % 2;
    String assetId = "https://data.perf.example/a/" + asset;
    String representationId = assetId + "/r" + representation;
    String snapshotId = representationId + "/s/" + snapshot;
    return new Subject(
        snapshot,
        asset,
        assetId,
        representationId,
        snapshotId,
        snapshot % 4 == 0 ? "manifest" : "content",
        Sha256.of(("snapshot " + snapshot).getBytes(StandardCharsets.UTF_8)).hex(),
        big ? 0 : asset % config.themes());
  }

  // --- reports ---

  /** A report slot: the facts of its document, without the signed bytes. */
  @SuppressWarnings("ArrayRecordComponent") // never compared; kept as int[] for 1M slots
  record Slot(
      int slot,
      int base,
      boolean variant,
      String id,
      int issuer,
      Subject subject,
      int[] statements,
      boolean withdrawn,
      boolean deleted,
      Instant storedAt,
      Instant issuedAt,
      @Nullable Instant validUntil) {}

  static boolean isVariant(int slot) {
    return slot % 100 == 99;
  }

  boolean isDeleted(int slot) {
    return slot % config.deleteEvery() == 7;
  }

  static boolean isWithdrawn(int slot) {
    return slot % 10 == 3;
  }

  static String reportId(int base) {
    return "https://reports.perf.example/r/" + base;
  }

  static Instant storedAt(int slot) {
    return REPORTS_START.plusSeconds(5L * slot);
  }

  Slot slot(int j) {
    boolean variant = isVariant(j);
    int base = variant ? j - 1 : j;
    SplittableRandom random = random("report", base);
    int issuer =
        config.issuers() == 1 || random.nextDouble() < config.skew()
            ? 0
            : 1 + random.nextInt(config.issuers() - 1);
    int snapshot =
        base < config.bigSnapshotSlots()
            ? config.bigSnapshot()
            : random.nextInt(config.snapshots());
    Subject subject = subject(snapshot);
    int[] statements = distinct(random, subject.theme(), PerfConfig.STATEMENTS_PER_REPORT);
    Instant issuedAt = REPORTS_START.minus(Duration.ofDays(30)).plusSeconds(3L * base);
    Instant validUntil = base % 4 == 0 ? null : issuedAt.plus(Duration.ofDays(365));
    return new Slot(
        j,
        base,
        variant,
        reportId(base),
        issuer,
        subject,
        statements,
        isWithdrawn(j),
        isDeleted(j),
        storedAt(j),
        issuedAt,
        validUntil);
  }

  String issuerUri(int issuer) {
    return issuerUris.apply(issuer);
  }

  /** The key of an issuer (derived when the data set is created). */
  TestReports.IssuerKey key(int issuer) {
    TestReports.IssuerKey key = keys[issuer];
    if (key == null) {
      key = PerfKeys.issuerKey(config.seed(), "issuer-" + issuer, issuerUri(issuer) + "/key-1");
      keys[issuer] = key;
    }
    return key;
  }

  private static String time(Instant instant) {
    return DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS));
  }

  /** The credential payload of a slot; a variant has the other outcomes. */
  byte[] payload(Slot slot) {
    return payload(slot, issuerUri(slot.issuer()));
  }

  /**
   * The payload, written with its members already in JCS order (RFC 8785: sorted keys, no
   * whitespace), so that the digest of the payload after JCS is the digest of these bytes ({@code
   * DataSetTest} checks it with off-core's JCS).
   */
  private byte[] payload(Slot slot, String issuer) {
    Subject s = slot.subject();
    StringBuilder records = new StringBuilder(2400);
    for (int r = 0; r < slot.statements().length; r++) {
      int st = slot.statements()[r];
      int d = definitionOf(st);
      boolean passed = ((slot.base() + r) % 3 != 0) != slot.variant();
      if (r > 0) {
        records.append(',');
      }
      records
          .append("{\"definition\":{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"")
          .append(definitionDigest(d))
          .append("\"},\"id\":\"")
          .append(definitionId(d))
          .append("\"},\"evidence\":[\"log\"],\"id\":\"a")
          .append(r)
          .append("\",\"kind\":\"test\",\"limitations\":[],\"parameters\":")
          .append(parameters(st))
          .append(",\"result\":{\"outcome\":\"")
          .append(passed ? "earl:passed" : "earl:failed")
          .append("\"}}");
    }
    String run = "https://runs.perf.example/" + slot.base();
    Instant validUntil = slot.validUntil();
    String payload =
        "{\"@context\":[\"https://www.w3.org/ns/credentials/v2\",{\"OffAssetSnapshot\":"
            + "\"https://www.open-fitness-framework.org/spec/0.3/AssetSnapshot\","
            + "\"OffFitnessReportCredential\":"
            + "\"https://www.open-fitness-framework.org/spec/0.3/FitnessReportCredential\","
            + "\"offReport\":{\"@id\":\"https://www.open-fitness-framework.org/spec/0.3/report\","
            + "\"@type\":\"@json\"}}],"
            + "\"credentialSubject\":{\"id\":\""
            + s.snapshotId()
            + "\",\"offReport\":{\"assertions\":["
            + records
            + "],\"assessment\":{\"endedAt\":\""
            + time(slot.issuedAt().minusSeconds(60))
            + "\",\"id\":\""
            + run
            + "\",\"method\":{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + METHOD_DIGEST
            + "\"},\"id\":\"https://methods.perf.example/m\"},\"mode\":\"earl:automatic\","
            + "\"operator\":\""
            + issuer
            + "\",\"tools\":[{\"id\":\"https://tools.perf.example/t\",\"version\":\"1\"}]},"
            + "\"coverage\":{\"kind\":\"complete\"},"
            + "\"evidence\":[{\"href\":\""
            + run
            + "/log\",\"id\":\"log\",\"mediaType\":\"application/json\",\"resource\":{"
            + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + METHOD_DIGEST
            + "\"},\"id\":\""
            + run
            + "/log\"},\"role\":\"log\"}],"
            + "\"issuedAt\":\""
            + time(slot.issuedAt())
            + "\",\"scope\":{\"kind\":\"whole\"},\"specVersion\":\"0.3-draft\","
            + "\"subject\":{\"assetId\":\""
            + s.assetId()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + s.digest()
            + "\"},\"digestKind\":\""
            + s.digestKind()
            + "\",\"representationId\":\""
            + s.representationId()
            + "\",\"snapshotId\":\""
            + s.snapshotId()
            + "\"}},\"type\":\"OffAssetSnapshot\"},"
            + "\"id\":\""
            + slot.id()
            + "\",\"issuer\":\""
            + issuer
            + "\",\"type\":[\"VerifiableCredential\",\"OffFitnessReportCredential\"],"
            + "\"validFrom\":\""
            + time(slot.issuedAt())
            + "\""
            + (validUntil == null ? "" : ",\"validUntil\":\"" + time(validUntil) + "\"")
            + "}";
    return payload.getBytes(StandardCharsets.UTF_8);
  }

  /**
   * A new report for the ingest measurement (AC-12): the subject and statements of an existing
   * slot, a new id, signed by the given issuer.
   *
   * @param n the number of the new report (unique in a run)
   * @param issuerUri the issuer (the test issuer, whose JWKS is served)
   * @param key its key
   * @return the JWS
   */
  byte[] ingestJws(int n, String issuerUri, TestReports.IssuerKey key) {
    int range = config.slots() - config.bigSnapshotSlots();
    Slot like = slot(config.bigSnapshotSlots() + (int) ((n * 7919L) % range));
    Slot fresh =
        new Slot(
            like.slot(),
            like.base(),
            false,
            "https://reports.perf.example/ingest/" + n,
            like.issuer(),
            like.subject(),
            like.statements(),
            false,
            false,
            like.storedAt(),
            like.issuedAt(),
            like.validUntil());
    return PerfKeys.sign(key, payload(fresh, issuerUri));
  }

  /** The signed report of a slot. */
  byte[] jws(Slot slot) {
    return PerfKeys.sign(key(slot.issuer()), payload(slot));
  }
}
