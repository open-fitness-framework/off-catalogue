package org.openfitnessframework.off.catalogue.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** PROJ-9 AC-9, AC-10: filter values, the prefix range and the cursor. */
class IssuerFilterTest {

  @Test
  void acceptsAbsoluteIssuersAndNonEmptyPrefixesOfAtMost2048Characters() {
    assertThat(IssuerFilter.isValidIssuer("https://issuer.test/jwks")).isTrue();
    assertThat(IssuerFilter.isValidIssuer("urn:x:y")).isTrue();
    assertThat(IssuerFilter.isValidIssuer("https://a.test/" + "a".repeat(2033))).isTrue();
    assertThat(IssuerFilter.isValidIssuer("https://a.test/" + "a".repeat(2034))).isFalse();
    assertThat(IssuerFilter.isValidIssuer("")).isFalse();
    assertThat(IssuerFilter.isValidIssuer("issuer.test/jwks")).isFalse();
    assertThat(IssuerFilter.isValidIssuer("https://a.test/a b")).isFalse();
    assertThat(IssuerFilter.isValidIssuer("https://a.test/\0")).isFalse();

    assertThat(IssuerFilter.isValidPrefix("h")).isTrue();
    assertThat(IssuerFilter.isValidPrefix("ä".repeat(2048))).isTrue();
    assertThat(IssuerFilter.isValidPrefix("😀".repeat(2048))).isTrue();
    assertThat(IssuerFilter.isValidPrefix("a".repeat(2049))).isFalse();
    assertThat(IssuerFilter.isValidPrefix("")).isFalse();
  }

  @Test
  void checksTheValueAgainstTheKind() {
    assertThat(IssuerFilter.all().value()).isNull();
    assertThat(IssuerFilter.issuer("https://a.test").kind()).isEqualTo(IssuerFilter.Kind.ISSUER);
    assertThat(IssuerFilter.prefix("https://").kind()).isEqualTo(IssuerFilter.Kind.PREFIX);
    assertThatThrownBy(() -> IssuerFilter.issuer("not a uri"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> IssuerFilter.prefix("")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new IssuerFilter(IssuerFilter.Kind.ALL, "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new IssuerFilter(IssuerFilter.Kind.PREFIX, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theUpperBoundOfAPrefixIsTheFirstStringThatNoLongerStartsWithIt() {
    assertThat(IssuerFilter.upperBound("https://")).isEqualTo("https:/0");
    assertThat(IssuerFilter.upperBound("a~")).isEqualTo("a\u007f");
    assertThat(IssuerFilter.upperBound("a퟿")).isEqualTo("a");
    assertThat(IssuerFilter.upperBound("a􏿿")).isEqualTo("b");
    assertThat(IssuerFilter.upperBound("􏿿􏿿")).isNull();
    assertThat(IssuerFilter.upperBound("￿")).isEqualTo("𐀀");
  }

  @Test
  void aCursorBelongsToItsFilter() {
    for (IssuerFilter filter :
        List.of(
            IssuerFilter.all(),
            IssuerFilter.issuer("https://a.test"),
            IssuerFilter.prefix("https://a.test"),
            IssuerFilter.prefix("ä"))) {
      String cursor = IssuerCursor.encode("https://a.test/x.y", filter);
      assertThat(cursor).matches("[A-Za-z0-9_-]+");
      assertThat(IssuerCursor.decode(cursor, filter)).isEqualTo("https://a.test/x.y");
    }
    String prefixCursor = IssuerCursor.encode("https://a.test/x", IssuerFilter.prefix("https://"));
    assertThatThrownBy(() -> IssuerCursor.decode(prefixCursor, IssuerFilter.issuer("https://x")))
        .isInstanceOf(InvalidIssuerCursorException.class);
    String empty = IssuerCursor.encode("", IssuerFilter.all());
    assertThatThrownBy(() -> IssuerCursor.decode(empty, IssuerFilter.all()))
        .isInstanceOf(InvalidIssuerCursorException.class);
    String nul = IssuerCursor.encode("a\0", IssuerFilter.all());
    assertThatThrownBy(() -> IssuerCursor.decode(nul, IssuerFilter.all()))
        .isInstanceOf(InvalidIssuerCursorException.class);
    // Not UTF-8
    assertThatThrownBy(() -> IssuerCursor.decode("_w", IssuerFilter.all()))
        .isInstanceOf(InvalidIssuerCursorException.class);
  }
}
