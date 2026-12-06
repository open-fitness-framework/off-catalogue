package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class QueryParametersTest {

  @Test
  void decodesPercentEncodingAndKeepsPlusSigns() {
    QueryParameters query = QueryParameters.parse("id=a%2Fb+c&x&&id=%E2%82%AC&=v");
    assertThat(query.all("id")).containsExactly("a/b+c", "€");
    assertThat(query.all("x")).containsExactly("");
    assertThat(query.all("missing")).isEmpty();
    assertThat(QueryParameters.parse(null).all("id")).isEmpty();
    assertThat(QueryParameters.parse("").all("id")).isEmpty();
  }

  @Test
  void keepsUndecodableValuesAsNull() {
    assertThat(QueryParameters.parse("id=%zz").all("id")).containsExactly((String) null);
    assertThat(QueryParameters.parse("id=%2").all("id")).containsExactly((String) null);
    assertThat(QueryParameters.parse("id=%C3%28").all("id")).containsExactly((String) null);
    assertThat(QueryParameters.parse("%zz=1").all("%zz")).isEmpty();
    assertThat(QueryParameters.decode("café")).isEqualTo("café");
  }

  @Test
  void encodesEverythingButUnreservedCharacters() {
    assertThat(PublicUrls.encode("https://e.org/a b+c~€"))
        .isEqualTo("https%3A%2F%2Fe.org%2Fa%20b%2Bc~%E2%82%AC");
  }

  @Test
  void validatesThePublicBaseUrl() {
    assertThat(PublicUrls.of(null).artifactBytes("ab")).isEqualTo("/artifacts/sha256/ab");
    assertThat(PublicUrls.of(" ").url("/x")).isEqualTo("/x");
    assertThat(PublicUrls.of("http://h:8080/ofc//").url("/x")).isEqualTo("http://h:8080/ofc/x");
    for (String bad :
        Arrays.asList(
            "ftp://h", "h/path", "https://h?q=1", "https://h#f", "https://u@h", "https://")) {
      assertThatThrownBy(() -> PublicUrls.of(bad))
          .as(bad)
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> PublicUrls.of("https://h/ a"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
