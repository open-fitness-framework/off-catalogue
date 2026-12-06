package org.openfitnessframework.off.catalogue.ownership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PublisherTest {

  @Test
  void checksTheSub() {
    assertThat(Publisher.isValidSub("a")).isTrue();
    assertThat(Publisher.isValidSub("ü".repeat(255))).isTrue();
    assertThat(Publisher.isValidSub("😀".repeat(255))).isTrue();
    assertThat(Publisher.isValidSub("😀".repeat(256))).isFalse();
    assertThat(Publisher.isValidSub("")).isFalse();
    assertThat(Publisher.isValidSub("erased:abc")).isFalse();
    assertThat(Publisher.isValidSub("a\0b")).isFalse();
    assertThat(Publisher.isValidSub("a\ud800")).isFalse();
    assertThat(Publisher.isValidSub("\udc00a")).isFalse();
    assertThat(Publisher.isValidSub("Erased:abc")).isTrue();
  }

  @Test
  void checksTheLabel() {
    assertThat(Publisher.isValidLabel("Alice Labs")).isTrue();
    assertThat(Publisher.isValidLabel("x".repeat(128))).isTrue();
    assertThat(Publisher.isValidLabel("x".repeat(129))).isFalse();
    assertThat(Publisher.isValidLabel("")).isFalse();
    assertThat(Publisher.isValidLabel("tab\there")).isFalse();
    assertThat(Publisher.isValidLabel("del\u007f")).isFalse();
    assertThat(Publisher.isValidLabel("c1\u0085")).isFalse();
  }

  @Test
  void validatesOnConstruction() {
    assertThatThrownBy(() -> new Publisher("erased:x", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Publisher("ok", "bad\nlabel"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new Publisher("secret-sub", "L").toString()).doesNotContain("secret-sub");
  }

  @Test
  void quotesLogValues() {
    assertThat(Publisher.quote("a\"b\\c\nd")).isEqualTo("\"a\\\"b\\\\c\\u000ad\"");
  }
}
