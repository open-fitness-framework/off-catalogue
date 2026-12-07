package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.definition;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.digest;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.payload;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.profile;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.record;
import static org.openfitnessframework.off.catalogue.search.SearchFixtures.requirement;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.search.SearchFixtures;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.catalogue.store.s3.S3Settings;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-12 AC-22 against the built image: withdrawing and reinstating a report and a profile with
 * the search before, after and with {@code withdrawn=include}; another publisher's withdrawal; a
 * profile pinning a withdrawn definition; {@code ofc artifact delete} of a report and of an
 * evidence object in the test bucket (versioning and object lock in governance mode), run in the
 * OFC container; and lifting the deletion. Every response is checked against the OpenAPI document.
 * All ids of this run are unique.
 */
class WithdrawalDeletionE2EIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RUN = UUID.randomUUID().toString();
  private static final String PUBLISHER = "e2e-withdrawal-publisher-" + RUN;
  private static final String OTHER_PUBLISHER = "e2e-withdrawal-other-" + RUN;
  private static final String BASE = "https://e2e.example/" + RUN;
  private static final String CHECK = BASE + "/definitions/check";
  private static final String PROFILE = BASE + "/profiles/p";
  private static final String PURPOSE = BASE + "/purposes/p";
  private static final String ASSET = BASE + "/assets/a";

  private static String issuer = "";
  private static TestReports.@Nullable IssuerKey key;
  private static String checkDigest = "";

  @BeforeAll
  static void seed() throws Exception {
    TestIssuer server = TestIssuer.get();
    String path = "/issuers/" + RUN + "/withdrawal/jwks";
    issuer = server.uri(path);
    key = TestReports.generate(issuer + "/key-1");
    server.serveJwks(path, TestReports.jwksOf(key));
    String check = definition(CHECK, "1");
    checkDigest = digest(check);
    assertStatus(publish(PUBLISHER, "/v1/definitions", bytes(check), "application/json"), 201);
  }

  // --- helpers ---

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static HttpResponse<byte[]> publish(String sub, String path, byte[] body, String type)
      throws Exception {
    return Api.post(
        path,
        HttpRequest.BodyPublishers.ofByteArray(body),
        "Authorization",
        "Bearer " + UploadE2EIT.token(sub, true),
        "Content-Type",
        type);
  }

  private static HttpResponse<byte[]> withdrawal(String method, String sub, String hex)
      throws Exception {
    return Api.send(
        method,
        "/v1/artifacts/sha256/" + hex + "/withdrawal",
        "Authorization",
        "Bearer " + UploadE2EIT.token(sub, true));
  }

  private static String report(String name, String snapshot) throws Exception {
    TestReports.IssuerKey signing = Objects.requireNonNull(key);
    byte[] jws =
        TestReports.sign(
            signing,
            payload(
                issuer,
                BASE + "/reports/" + name,
                SearchFixtures.Subject.of(ASSET, snapshot),
                List.of(record("a", CHECK, checkDigest, "{}", "earl:passed"))));
    assertStatus(publish(PUBLISHER, "/v1/reports", jws, "application/vc+jwt"), 201);
    return Sha256.of(jws).hex();
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void assertStatus(HttpResponse<byte[]> response, int status) {
    assertThat(response.statusCode())
        .as(new String(response.body(), StandardCharsets.UTF_8))
        .isEqualTo(status);
  }

  private static void assertProblem(HttpResponse<byte[]> response, int status, String code) {
    assertStatus(response, status);
    assertThat(json(response).path("code").asString()).isEqualTo(code);
  }

  /** AC-24: no wording of validity, trust, fitness or revocation; no publisher sub. */
  private static void noWording(HttpResponse<byte[]> response) {
    String text = new String(response.body(), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
    for (String word :
        List.of("revoked", "invalid\"", "verified", "trusted", "\"sub\"", PUBLISHER)) {
      assertThat(text).doesNotContain(word);
    }
  }

  private static List<String> digests(String pathAndQuery) throws Exception {
    HttpResponse<byte[]> response = Api.get(pathAndQuery);
    assertStatus(response, 200);
    noWording(response);
    List<String> digests = new ArrayList<>();
    json(response)
        .path("items")
        .forEach(item -> digests.add(item.path("digest").path("value").asString()));
    return digests;
  }

  private static S3Client s3() {
    S3Settings settings = TestEnvironment.s3Settings();
    return S3Client.builder()
        .region(Region.of(settings.region()))
        .endpointOverride(URI.create(Objects.requireNonNull(settings.endpoint())))
        .forcePathStyle(true)
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey())))
        .httpClient(UrlConnectionHttpClient.create())
        .build();
  }

  private static Docker.Result ofc(String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of("ofc"));
    command.addAll(List.of(args));
    return Docker.exec(Docker.container("ofc"), command.toArray(String[]::new));
  }

  // --- withdrawal ---

  @Test
  void aReportIsWithdrawnHiddenFromSearchAndReinstated() throws Exception {
    String hex = report("withdrawn", "s1");
    String search =
        "/v1/reports?snapshotId=" + enc(SearchFixtures.Subject.of(ASSET, "s1").snapshotId());
    assertThat(digests(search)).containsExactly(hex);

    // AC-3: another publisher
    assertProblem(withdrawal("PUT", OTHER_PUBLISHER, hex), 403, "WITHDRAWAL_NOT_PERMITTED");
    assertThat(digests(search)).containsExactly(hex);

    HttpResponse<byte[]> withdrawn = withdrawal("PUT", PUBLISHER, hex);
    assertStatus(withdrawn, 200);
    noWording(withdrawn);
    String at = json(withdrawn).path("withdrawnAt").asString();
    assertThat(at).isNotEmpty();
    assertThat(digests(search)).isEmpty();
    assertThat(digests(search + "&withdrawn=include")).containsExactly(hex);
    // AC-8: the bytes are still served
    assertStatus(Api.get("/artifacts/sha256/" + hex), 200);
    assertThat(json(Api.get("/v1/artifacts/sha256/" + hex)).path("withdrawnAt").asString())
        .isEqualTo(at);

    assertStatus(withdrawal("DELETE", PUBLISHER, hex), 200);
    assertThat(digests(search)).containsExactly(hex);
  }

  @Test
  void aProfileIsWithdrawnAndAWithdrawnDefinitionCannotBePinned() throws Exception {
    String document =
        profile(PROFILE, "1", PURPOSE, List.of(requirement("r1", CHECK, checkDigest, "{}")));
    assertStatus(publish(PUBLISHER, "/v1/profiles", bytes(document), "application/json"), 201);
    String hex = digest(document);
    String search = "/v1/profiles?purpose=" + enc(PURPOSE);
    assertThat(digests(search)).containsExactly(hex);
    assertProblem(withdrawal("PUT", OTHER_PUBLISHER, hex), 403, "WITHDRAWAL_NOT_PERMITTED");
    assertStatus(withdrawal("PUT", PUBLISHER, hex), 200);
    assertThat(digests(search)).isEmpty();
    assertThat(digests(search + "&withdrawn=include")).containsExactly(hex);
    assertStatus(withdrawal("DELETE", PUBLISHER, hex), 200);
    assertThat(digests(search)).containsExactly(hex);

    // AC-9
    String definitionDigest = checkDigest;
    assertStatus(withdrawal("PUT", PUBLISHER, definitionDigest), 200);
    String second =
        profile(PROFILE, "2", PURPOSE, List.of(requirement("r1", CHECK, checkDigest, "{}")));
    HttpResponse<byte[]> refused =
        publish(PUBLISHER, "/v1/profiles", bytes(second), "application/json");
    assertProblem(refused, 422, "DEFINITION_WITHDRAWN");
    assertStatus(withdrawal("DELETE", PUBLISHER, definitionDigest), 200);
    assertStatus(publish(PUBLISHER, "/v1/profiles", bytes(second), "application/json"), 201);
  }

  // --- legal deletion ---

  @Test
  void deletingAReportRecalculatesTheIssuerDirectory() throws Exception {
    assumeTrue(TestEnvironment.composeEnvironment(), "needs the containers of compose.test.yml");
    String kept = report("kept", "s2");
    String deleted = report("deleted", "s3");
    String issuers = "/v1/issuers?issuer=" + enc(issuer);
    assertThat(json(Api.get(issuers)).path("items").get(0).path("reportCount").asLong())
        .isGreaterThanOrEqualTo(2);
    long before = json(Api.get(issuers)).path("items").get(0).path("reportCount").asLong();

    Docker.Result result =
        ofc("artifact", "delete", "--digest", deleted, "--reason", "court-order");
    assertThat(result.exitCode()).as(result.output()).isZero();
    assertThat(result.output())
        .contains("Digest: " + deleted)
        .contains("Artifact type: report")
        .contains("Reason: court-order");

    HttpResponse<byte[]> gone = Api.get("/artifacts/sha256/" + deleted);
    assertProblem(gone, 410, "ARTIFACT_DELETED");
    assertThat(json(gone).path("reason").asString()).isEqualTo("court-order");
    assertThat(json(gone).path("deletedAt").asString()).isNotEmpty();
    assertThat(digests("/v1/reports?issuer=" + enc(issuer) + "&withdrawn=include"))
        .contains(kept)
        .doesNotContain(deleted);
    assertThat(json(Api.get(issuers)).path("items").get(0).path("reportCount").asLong())
        .isEqualTo(before - 1);
  }

  @Test
  void deletingEvidenceRemovesEveryVersionAndLiftingAllowsItAgain() throws Exception {
    assumeTrue(TestEnvironment.composeEnvironment(), "needs the containers of compose.test.yml");
    byte[] evidence = bytes("{\"evidence\":\"" + RUN + "\"}");
    String hex = Sha256.of(evidence).hex();
    assertStatus(
        UploadE2EIT.upload(PUBLISHER, "evidence", null, evidence, "application/json"), 201);
    String key = "sha256/" + hex;
    try (S3Client s3 = s3()) {
      String bucket = TestEnvironment.s3Settings().bucket();
      assertThat(s3.listObjectVersions(b -> b.bucket(bucket).prefix(key)).versions()).isNotEmpty();

      Docker.Result result =
          ofc("artifact", "delete", "--digest", hex, "--reason", "personal-data");
      assertThat(result.exitCode()).as(result.output()).isZero();
      assertThat(result.output()).contains("Reason: personal-data");
      ListObjectVersionsResponse left = s3.listObjectVersions(b -> b.bucket(bucket).prefix(key));
      assertThat(left.versions()).isEmpty();
      assertThat(left.deleteMarkers()).isEmpty();

      for (String path : List.of("/artifacts/sha256/" + hex, "/v1/artifacts/sha256/" + hex)) {
        HttpResponse<byte[]> gone = Api.get(path);
        assertProblem(gone, 410, "ARTIFACT_DELETED");
        assertThat(json(gone).path("reason").asString()).isEqualTo("personal-data");
      }
      HttpResponse<byte[]> again =
          UploadE2EIT.upload(OTHER_PUBLISHER, "evidence", null, evidence, "application/json");
      assertProblem(again, 409, "ARTIFACT_DELETED");

      // AC-15: a repeated run keeps the first time and category
      Docker.Result repeated = ofc("artifact", "delete", "--digest", hex, "--reason", "other");
      assertThat(repeated.exitCode()).as(repeated.output()).isZero();
      assertThat(repeated.output()).contains("Already deleted").contains("Reason: personal-data");

      // AC-18
      Docker.Result lifted = ofc("artifact", "lift-deletion", "--digest", hex);
      assertThat(lifted.exitCode()).as(lifted.output()).isZero();
      assertStatus(
          UploadE2EIT.upload(PUBLISHER, "evidence", null, evidence, "application/json"), 201);
      HttpResponse<byte[]> bytes = Api.get("/artifacts/sha256/" + hex);
      assertStatus(bytes, 200);
      assertThat(bytes.body()).isEqualTo(evidence);
    }
  }
}
