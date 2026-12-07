package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PROJ-11 AC-1 and AC-3: the vendored copy is unchanged (against {@code SHA256SUMS} and the digests
 * of each example's {@code artifacts.json}), and the reports signed now have exactly the digests
 * the examples pin.
 */
class VendoredExamplesTest {

  private static final Examples EXAMPLES = Examples.read(Repository.examples());

  private static Map<String, String> sums() throws IOException {
    Map<String, String> sums = new TreeMap<>();
    for (String line :
        Files.readAllLines(Repository.vendor().resolve("SHA256SUMS"), StandardCharsets.UTF_8)) {
      String[] parts = line.split(" {2}", 2);
      sums.put(parts[1], parts[0]);
    }
    return sums;
  }

  private static Map<String, String> files(Path root) throws IOException {
    Map<String, String> files = new TreeMap<>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        String name = "examples/" + root.relativize(file).toString().replace('\\', '/');
        files.put(name, Examples.sha256(Files.readAllBytes(file)));
      }
    }
    return files;
  }

  @Test
  void everyVendoredFileHasTheDigestOfTheCommittedList() throws IOException {
    Map<String, String> sums = sums();
    Map<String, String> files = files(Repository.examples());
    assertThat(files.keySet()).isEqualTo(sums.keySet());
    files.forEach((name, digest) -> assertThat(digest).as(name).isEqualTo(sums.get(name)));
  }

  @Test
  void theCopyHoldsTheThreeExamplesWithSourceNoteAndLicense() throws IOException {
    assertThat(EXAMPLES.examples())
        .extracting(Examples.Example::name)
        .containsExactly("appendix-a", "inspire-road-network", "tree-vitality-orthoimagery");
    String note =
        Files.readString(Repository.vendor().resolve("SOURCE.md"), StandardCharsets.UTF_8);
    assertThat(note)
        .contains("https://github.com/open-fitness-framework/off-specification")
        .contains("`6caf96d")
        .contains("spec/0.3/examples/")
        .contains("| Commit date |")
        .contains("| Synced |")
        .contains("Apache License 2.0");
    assertThat(Files.readString(Repository.vendor().resolve("LICENSE"), StandardCharsets.UTF_8))
        .contains("Apache License")
        .contains("Version 2.0, January 2004");
  }

  @Test
  void theScopeOfTheProductDecisionIsLoaded() {
    // AC-5: 12 definitions, 3 profiles, 7 reports; six issuers (AC-14) and six requests (AC-9)
    assertThat(EXAMPLES.definitions()).hasSize(12);
    assertThat(EXAMPLES.profiles()).hasSize(3);
    assertThat(EXAMPLES.reports()).hasSize(7);
    assertThat(EXAMPLES.issuers()).hasSize(6);
    assertThat(EXAMPLES.requests()).hasSize(6);
  }

  @Test
  void everyReportSignedNowHasThePinnedDigest() {
    Set<String> signed = new TreeSet<>();
    for (Examples.Report report : EXAMPLES.reports()) {
      byte[] jws = report.sign();
      assertThat(Examples.sha256(jws)).as(report.name()).isEqualTo(report.digest());
      // deterministic (RFC 6979): signing again gives the same bytes
      assertThat(report.sign()).isEqualTo(jws);
      signed.add(report.digest());
    }
    for (Examples.Request request : EXAMPLES.requests()) {
      for (Object resource : Json.array(request.json(), "reportResources")) {
        String digest =
            Json.string(Json.object(Json.object(resource, "resource"), "digest"), "value");
        assertThat(signed).as(request.name()).contains(digest);
      }
    }
  }

  @Test
  void everyProfileOfARequestAndEveryDefinitionOfAProfileIsLoaded() {
    Set<String> profiles = new TreeSet<>();
    EXAMPLES.profiles().forEach(p -> profiles.add(p.digest()));
    Set<String> definitions = new TreeSet<>();
    EXAMPLES.definitions().forEach(d -> definitions.add(d.digest()));
    for (Examples.Request request : EXAMPLES.requests()) {
      String profile =
          Json.string(Json.object(Json.object(request.json(), "profile"), "digest"), "value");
      assertThat(profiles).as(request.name()).contains(profile);
    }
    for (Examples.Document profile : EXAMPLES.profiles()) {
      for (Object requirement : Json.array(profile.json(), "requirements")) {
        Map<String, Object> definition =
            Json.object(
                Json.object(Json.object(requirement, "requirement"), "statement"), "definition");
        assertThat(definitions)
            .as(profile.name())
            .contains(Json.string(Json.object(definition, "digest"), "value"));
      }
    }
  }

  @Test
  void issuersCarryTheKidsOfTheirReportsAndOnlyPublicKeys() {
    EXAMPLES
        .issuers()
        .forEach((issuer, keys) -> {
          assertThat(keys).isNotEmpty();
          for (Map<String, Object> jwk : keys) {
            assertThat(jwk).doesNotContainKey("d");
            assertThat(String.valueOf(jwk.get("kid"))).startsWith(issuer);
          }
        });
  }

  private static Path copy(Path target) throws IOException {
    try (Stream<Path> walk = Files.walk(Repository.examples())) {
      for (Path source : walk.toList()) {
        Path destination = target.resolve(Repository.examples().relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(destination);
        } else {
          Files.copy(source, destination);
        }
      }
    }
    return target;
  }

  @Test
  void aFileChangedByHandIsNamed(@TempDir Path temp) throws IOException {
    Path copy = copy(temp.resolve("examples"));
    Path profile = copy.resolve("inspire-road-network").resolve("profile.json");
    Files.writeString(
        profile, Files.readString(profile, StandardCharsets.UTF_8) + " ", StandardCharsets.UTF_8);
    assertThatThrownBy(() -> Examples.read(copy))
        .isInstanceOf(Examples.ExampleException.class)
        .hasMessageContaining("inspire-road-network/profile.json")
        .hasMessageContaining("differs from the digest");
    // and the committed list names it too
    assertThat(files(copy))
        .doesNotContainEntry(
            "examples/inspire-road-network/profile.json",
            sums().get("examples/inspire-road-network/profile.json"));
  }

  @Test
  void aKeyThatDoesNotFitItsCoordinatesIsRefused(@TempDir Path temp) throws IOException {
    Path copy = copy(temp.resolve("examples"));
    Path key = copy.resolve("appendix-a/src/keys/TEST-ONLY-issuer.private.jwk.json");
    Map<String, Object> jwk = Json.object(Json.parse(Files.readAllBytes(key)), "key");
    Map<String, Object> changed = new java.util.LinkedHashMap<>(jwk);
    changed.put("x", jwk.get("y"));
    Files.writeString(key, Json.write(changed), StandardCharsets.UTF_8);
    assertThatThrownBy(() -> Examples.read(copy))
        .hasMessageContaining("appendix-a/src/keys/TEST-ONLY-issuer.private.jwk.json");
  }

  @Test
  void aMissingExamplesFolderIsNamed(@TempDir Path temp) {
    assertThatThrownBy(() -> Examples.read(temp)).hasMessageContaining("no examples");
  }

  @Test
  void requestsAreReadFromRequestJsonAndTheRequestsFolder() {
    List<String> names = EXAMPLES.requests().stream().map(Examples.Request::name).toList();
    assertThat(names)
        .contains("appendix-a/request.json")
        .anyMatch(n -> n.startsWith("inspire-road-network/requests/"))
        .anyMatch(n -> n.startsWith("tree-vitality-orthoimagery/requests/"));
  }
}
