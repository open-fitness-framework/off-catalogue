package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/** The JSON reader and the JCS form, compared with off-core on every vendored JSON file. */
class JsonAndJcsTest {

  @Test
  void jcsEqualsOffCoreOnEveryVendoredJsonFile() throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(Repository.examples())) {
      files = walk.filter(p -> p.toString().endsWith(".json")).sorted().toList();
    }
    assertThat(files).hasSizeGreaterThan(50);
    for (Path file : files) {
      byte[] bytes = Files.readAllBytes(file);
      Validation<JsonValue> parsed = OffJson.parse(bytes);
      assertThat(parsed.isValid()).as(file.toString()).isTrue();
      byte[] expected = org.openfitnessframework.off.core.canon.Jcs.write(parsed.value()).value();
      assertThat(new String(Jcs.canonical(Json.parse(bytes)), StandardCharsets.UTF_8))
          .as(file.toString())
          .isEqualTo(new String(expected, StandardCharsets.UTF_8));
    }
  }

  @Test
  void jcsSortsByUtf16CodeUnitsAndEscapesMinimally() {
    Object value =
        Json.parse(
            "{\"\uFB03\":2,\"b\":1,\"a\":[true,false,null],\"\u20ac\":\"x\",\"\uD83D\uDE00\":\"\\u0001\\n\\\"é\"}");
    assertThat(new String(Jcs.canonical(value), StandardCharsets.UTF_8))
        .isEqualTo(
            "{\"a\":[true,false,null],\"b\":1,\"\u20ac\":\"x\",\"\uD83D\uDE00\":\"\\u0001\\n\\\"é\",\"\uFB03\":2}");
  }

  @ParameterizedTest
  @CsvSource({
    "0, 0",
    "-0, 0",
    "1, 1",
    "-1, -1",
    "1.5, 1.5",
    "100, 100",
    "1e21, 1e+21",
    "1e20, 100000000000000000000",
    "0.000001, 0.000001",
    "0.0000001, 1e-7",
    "123456789012345678901234, 1.2345678901234569e+23",
    "4.5e-10, 4.5e-10",
    "2018, 2018",
    "31536000, 31536000",
    "0.1, 0.1",
    "1.0, 1"
  })
  void numbersAsInEcmaScript(String json, String expected) {
    assertThat(new String(Jcs.canonical(Json.parse(json)), StandardCharsets.UTF_8))
        .isEqualTo(expected);
  }

  @Test
  void writeKeepsInsertionOrder() {
    assertThat(Json.write(Map.of("k", List.of(1L, "s")))).isEqualTo("{\"k\":[1,\"s\"]}");
    assertThat(Json.write(Json.parse("{\"z\":1,\"a\":2}"))).isEqualTo("{\"z\":1,\"a\":2}");
  }

  @Test
  void readsEveryKindOfValue() {
    Map<String, Object> object =
        Json.object(
            Json.parse(
                " {\"s\":\"a\\/b\\b\\f\\r\\t\\u00e9\",\"n\":-1.25E+2,\"t\":true,\"z\":null,\"o\":{},\"a\":[]} "),
            "doc");
    assertThat(object.get("s")).isEqualTo("a/b\b\f\r\té");
    assertThat(object.get("n")).isEqualTo(new BigDecimal("-1.25E+2"));
    assertThat(object.get("t")).isEqualTo(true);
    assertThat(object.get("z")).isSameAs(Json.NULL);
    assertThat(Json.NULL).hasToString("null");
    assertThat(Json.member(object, "missing")).isEmpty();
    assertThat(Json.member(object, "t")).contains(true);
    assertThat(Json.object(object, "o")).isEmpty();
    assertThat(Json.array(object, "a")).isEmpty();
    assertThat(Json.string(object, "s")).startsWith("a/b");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"a\":1,\"a\":2}| duplicate member name",
        "{\"a\":1} x| trailing content",
        "[1,]| unexpected character",
        "{\"a\" 1}| expected",
        "{1:2}| member name expected",
        "\"abc| unterminated string",
        "01| trailing content",
        "1.| digit expected",
        "1e| digit expected",
        "tru| invalid literal",
        "\"\\x\"| invalid escape",
        "\"\\u12zz\"| invalid unicode escape",
        "\"\\u12| short unicode escape",
        "[| unexpected end",
        "\"\\| unterminated escape",
        "-| unexpected character"
      })
  void refusesWhatIsNotStrictJson(String text, String message) {
    assertThatThrownBy(() -> Json.parse(text))
        .isInstanceOf(Json.JsonException.class)
        .hasMessageContaining(message);
  }

  @Test
  void refusesControlCharactersBomInvalidUtf8AndDeepNesting() {
    assertThatThrownBy(() -> Json.parse("\"a\u0001\"")).hasMessageContaining("control character");
    assertThatThrownBy(() -> Json.parse("\uFEFF{}")).hasMessageContaining("byte order mark");
    assertThatThrownBy(() -> Json.parse(new byte[] {'"', (byte) 0xC3, '"'}))
        .hasMessageContaining("not UTF-8");
    assertThatThrownBy(() -> Json.parse("[".repeat(100) + "]".repeat(100)))
        .hasMessageContaining("nested too deeply");
  }

  @Test
  void shapeErrorsNameTheMember() {
    Map<String, Object> object = Json.object(Json.parse("{\"a\":1}"), "doc");
    assertThatThrownBy(() -> Json.string(object, "a")).hasMessageContaining("member a");
    assertThatThrownBy(() -> Json.object(object, "a")).hasMessageContaining("member a");
    assertThatThrownBy(() -> Json.array(object, "b")).hasMessageContaining("member b");
    assertThatThrownBy(() -> Json.object((Object) List.of(), "doc"))
        .hasMessageContaining("doc is not a JSON object");
  }

  @Test
  void jcsRefusesWhatIsNotJson() {
    assertThatThrownBy(() -> Jcs.canonical(new Object()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Jcs.number(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
  }
}
