package org.openfitnessframework.off.catalogue.server.pages;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The readable JSON of the pages: indented, numbers and strings exactly as stored. */
class JsonTextTest {

  @Test
  void indentsObjectsAndArrays() {
    assertThat(JsonText.indent("{\"a\":1,\"b\":[true,null],\"c\":{}}"))
        .isEqualTo("{\n  \"a\": 1,\n  \"b\": [\n    true,\n    null\n  ],\n  \"c\": {}\n}");
  }

  @Test
  void keepsNumbersAndStringsExactly() {
    assertThat(JsonText.indent("[1.000000000000000000001, 1E400, \"a, b: {c} [d] \\\" e\"]"))
        .isEqualTo("[\n  1.000000000000000000001,\n  1E400,\n  \"a, b: {c} [d] \\\" e\"\n]");
  }

  @Test
  void replacesExistingWhitespaceAndKeepsEmptyContainersShort() {
    assertThat(JsonText.indent(" { \"a\" :\n [ ] ,\t\"b\": { \r\n } } "))
        .isEqualTo("{\n  \"a\": [],\n  \"b\": {}\n}");
  }

  @Test
  void anEscapedBackslashEndsTheString() {
    assertThat(JsonText.indent("{\"a\":\"x\\\\\",\"b\":2}"))
        .isEqualTo("{\n  \"a\": \"x\\\\\",\n  \"b\": 2\n}");
  }

  @Test
  void unbalancedTextDoesNotFail() {
    assertThat(JsonText.indent("}]")).isEqualTo("\n}\n]");
  }
}
