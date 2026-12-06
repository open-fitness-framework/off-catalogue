package org.openfitnessframework.off.catalogue.server.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** PROJ-16 AC-4 and EC-9: the Content-Digest header as an RFC 8941 dictionary. */
class ContentDigestHeaderTest {

  private static final String EMPTY_SHA256 =
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
  private static final String EMPTY_MEMBER =
      "sha-256=:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=:";

  @Test
  void readsTheSha256Member() {
    assertThat(ContentDigestHeader.expectedSha256(List.of(EMPTY_MEMBER))).hasValue(EMPTY_SHA256);
    assertThat(
            ContentDigestHeader.expectedSha256(
                List.of("sha-512=:AAAA:;p=1, " + EMPTY_MEMBER + ";x;y=?0")))
        .hasValue(EMPTY_SHA256);
    assertThat(ContentDigestHeader.expectedSha256(List.of("sha-512=:AAAA:", EMPTY_MEMBER)))
        .hasValue(EMPTY_SHA256);
  }

  @Test
  void withoutSha256ThereIsNoExpectedDigest() {
    assertThat(ContentDigestHeader.expectedSha256(List.of())).isEmpty();
    assertThat(ContentDigestHeader.expectedSha256(List.of("sha-512=:AAAA:"))).isEmpty();
    assertThat(ContentDigestHeader.expectedSha256(List.of("unixsum=42, md5=:AAAA:"))).isEmpty();
  }

  @Test
  void theLastSha256MemberWins() {
    assertThat(ContentDigestHeader.expectedSha256(List.of("sha-256=:AAAA:, " + EMPTY_MEMBER)))
        .hasValue(EMPTY_SHA256);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "   ",
        "sha-256",
        "sha-256=abc",
        "sha-256=:AAAA:",
        "sha-256=(:AAAA:)",
        "sha-256=\"x\"",
        "sha-256=1",
        "sha-256=?1"
      })
  void refusesAnInvalidSha256Member(String header) {
    assertThatThrownBy(() -> ContentDigestHeader.expectedSha256(List.of(header)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "SHA-256=:AAAA:",
        "sha-256=:AAAA:,",
        ",sha-256=:AAAA:",
        "a=:AA$A:",
        "a=:AAAA",
        "a=\"unterminated",
        "a=\"bad\\escape\"",
        "a=\"tab\there\"",
        "a=1234567890123456",
        "a=1234567890123.5",
        "a=1.2345",
        "a=1.",
        "a=-",
        "a=?2",
        "a=(1 2",
        "a=(1,2)",
        "a=@",
        "a;=1",
        "a=1 b=2",
        "a=xä",
        "a=\u0001",
        "a=:A===:"
      })
  void refusesInvalidDictionaries(String header) {
    assertThatThrownBy(() -> ContentDigestHeader.expectedSha256(List.of(header)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void parsesEveryItemType() {
    Map<String, Object> members =
        ContentDigestHeader.parse(
            " a=1, b=-2.5, c=\"q\\\"s\\\\\", d=tok/en:x, e=?1, f=(1 \"x\" y;p=1);q, g, *h=:AQ==:\t");
    assertThat(members.get("a")).isEqualTo(1L);
    assertThat(members.get("b")).isEqualTo(-2.5);
    assertThat(members.get("c")).isEqualTo("q\"s\\");
    assertThat(members.get("d")).isEqualTo("tok/en:x");
    assertThat(members.get("e")).isEqualTo(true);
    assertThat(members.get("f")).isEqualTo(List.of());
    assertThat(members.get("g")).isEqualTo(true);
    assertThat((byte[]) members.get("*h")).containsExactly(1);
    assertThat(ContentDigestHeader.parse("a=()").get("a")).isEqualTo(List.of());
    assertThat(ContentDigestHeader.parse("a=?0").get("a")).isEqualTo(false);
  }
}
