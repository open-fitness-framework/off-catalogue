package org.openfitnessframework.off.catalogue.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ValuesTest {

  private static final String EMPTY =
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  @Test
  void hasExactlyTheNineTypes() {
    assertThat(ArtifactType.values())
        .extracting(ArtifactType::specName)
        .containsExactly(
            "report",
            "profile",
            "definition",
            "method",
            "schema",
            "schema-bundle",
            "codelist",
            "configuration",
            "evidence");
    assertThat(ArtifactType.fromSpecName("schema-bundle")).contains(ArtifactType.SCHEMA_BUNDLE);
    assertThat(ArtifactType.fromSpecName("Report")).isEmpty();
    assertThat(ArtifactType.fromSpecName("credential")).isEmpty();
    assertThat(ArtifactType.REPORT.inDatabase()).isTrue();
    assertThat(ArtifactType.EVIDENCE.inDatabase()).isFalse();
    assertThat(ArtifactType.EVIDENCE.hasIds()).isFalse();
    assertThat(ArtifactType.METHOD.hasIds()).isTrue();
  }

  @Test
  void computesSha256() {
    Sha256 digest = Sha256.of(new byte[0]);
    assertThat(digest.hex()).isEqualTo(EMPTY);
    assertThat(digest).hasToString(EMPTY);
    assertThat(digest.base64()).isEqualTo("47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=");
    assertThat(digest.blobKey()).isEqualTo("sha256/" + EMPTY);
    assertThat(Sha256.parse(EMPTY)).contains(digest);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "e3b0",
        "E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855",
        "g3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b8555"
      })
  void refusesMalformedDigests(String value) {
    assertThat(Sha256.isValid(value)).isFalse();
    assertThat(Sha256.parse(value)).isEmpty();
    assertThatThrownBy(() -> new Sha256(value)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void refusesRawDigestsOfTheWrongLength() {
    assertThatThrownBy(() -> Sha256.ofBytes(new byte[31]))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://example.org/profiles/a",
        "urn:off:profile:1",
        "https://example.org/a?b=c#frag",
        "https://example.org/caf%C3%A9",
        "tag:example.org,2026:x"
      })
  void acceptsAbsoluteUris(String id) {
    assertThat(ArtifactIds.isValid(id)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "relative/path",
        "/root/path",
        ":no-scheme",
        "1http://example.org",
        "http:",
        "https://example.org/a b",
        "https://example.org/café",
        "https://example.org/%zz",
        "https://example.org/%a",
        "ht_tp://example.org",
        "https://example.org/\"quoted\""
      })
  void refusesOtherIds(String id) {
    assertThat(ArtifactIds.isValid(id)).isFalse();
  }

  @Test
  void limitsIdsTo2048Characters() {
    String prefix = "https://example.org/";
    String longest = prefix + "a".repeat(2048 - prefix.length());
    assertThat(ArtifactIds.isValid(longest)).isTrue();
    assertThat(ArtifactIds.isValid(longest + "a")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "application/json",
        "application/vnd.off.profile+json",
        "text/plain; charset=utf-8",
        "text/plain;format=\"a b\""
      })
  void acceptsMediaTypes(String mediaType) {
    assertThat(MediaTypes.isValid(mediaType)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "json", "application/", "text/plain\r\nX: y", "a/b;c"})
  void refusesOtherMediaTypes(String mediaType) {
    assertThat(MediaTypes.isValid(mediaType)).isFalse();
  }

  @Test
  void refusesOverlongMediaTypes() {
    assertThat(MediaTypes.isValid("application/" + "x".repeat(250))).isFalse();
  }

  @Test
  void cursorRoundTripsAndIsBoundToTheId() {
    Sha256 digest = Sha256.of("x".getBytes(StandardCharsets.UTF_8));
    Instant at = Instant.parse("2026-12-06T12:00:00.123456Z");
    String cursor = new VersionsCursor(at, digest).encode("urn:a");

    assertThat(VersionsCursor.decode(cursor, "urn:a")).isEqualTo(new VersionsCursor(at, digest));
    assertThat(cursor).doesNotContain(digest.hex()).matches("[A-Za-z0-9_-]+");
    assertThatThrownBy(() -> VersionsCursor.decode(cursor, "urn:b"))
        .isInstanceOf(InvalidCursorException.class);
  }

  @Test
  void cursorBeforeTheEpochRoundTrips() {
    Sha256 digest = Sha256.of(new byte[0]);
    Instant at = Instant.parse("1969-12-31T23:59:59.000001Z");
    assertThat(VersionsCursor.decode(new VersionsCursor(at, digest).encode("urn:a"), "urn:a"))
        .isEqualTo(new VersionsCursor(at, digest));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "!!!",
        "djEuMS5hYmMuZGVm",
        // v2.1.<digest>.<fp>
        "djIuMS5lM2IwYzQ0Mjk4ZmMxYzE0OWFmYmY0Yzg5OTZmYjkyNDI3YWU0MWU0NjQ5YjkzNGNhNDk1OTkxYjc4NTJiODU1LjAwMDAwMDAwMDAwMDAwMDA"
      })
  void refusesMalformedCursors(String cursor) {
    assertThatThrownBy(() -> VersionsCursor.decode(cursor, "urn:a"))
        .isInstanceOf(InvalidCursorException.class);
  }

  @Test
  void refusesCursorsWithABadTime() {
    Sha256 digest = Sha256.of(new byte[0]);
    String good = new VersionsCursor(Instant.EPOCH, digest).encode("urn:a");
    String plain =
        new String(java.util.Base64.getUrlDecoder().decode(good), StandardCharsets.US_ASCII);
    String bad = plain.replaceFirst("\\.0\\.", ".x.");
    String encoded =
        java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(bad.getBytes(StandardCharsets.US_ASCII));
    assertThatThrownBy(() -> VersionsCursor.decode(encoded, "urn:a"))
        .isInstanceOf(InvalidCursorException.class);
  }

  @Test
  void blobStoreUnavailableNamesTheCause() {
    BlobStoreUnavailableException e = new BlobStoreUnavailableException("cause", true, null);
    assertThat(e).hasMessage("cause");
    assertThat(e.configurationProblem()).isTrue();
    assertThat(new BlobNotFoundException(Sha256.of(new byte[0])))
        .hasMessageContaining("sha256/" + EMPTY);
  }
}
