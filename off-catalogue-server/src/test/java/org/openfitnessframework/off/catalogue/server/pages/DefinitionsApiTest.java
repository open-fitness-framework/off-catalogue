package org.openfitnessframework.off.catalogue.server.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.CHECK;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.MARKUP;
import static org.openfitnessframework.off.catalogue.server.pages.PageCatalogue.MEASURE;

import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.server.OpenApiDocument;
import org.openfitnessframework.off.catalogue.server.PublicUrls;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code GET /v1/definitions} (PROJ-15 AC-1, AC-2), every answer checked against the contract. */
class DefinitionsApiTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());

  private static PageCatalogue catalogue;

  @BeforeAll
  static void start() throws Exception {
    catalogue = new PageCatalogue(OperatorSettings.none(), "https://ofc.example");
  }

  @AfterAll
  static void stop() throws Exception {
    catalogue.close();
  }

  private static HttpResponse<byte[]> get(String pathAndQuery) throws Exception {
    HttpResponse<byte[]> response = catalogue.getBytes(pathAndQuery);
    List<String> errors =
        CONTRACT.validate(
            "GET",
            URI.create(pathAndQuery).getRawPath(),
            response.statusCode(),
            response.headers(),
            response.body());
    assertThat(errors).as("contract of GET %s", pathAndQuery).isEmpty();
    return response;
  }

  private static JsonNode json(HttpResponse<byte[]> response) {
    return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static List<String> digests(JsonNode body) {
    List<String> out = new ArrayList<>();
    body.path("items").forEach(item -> out.add(item.path("digest").path("value").asString()));
    return out;
  }

  /** Follows the next links, relative to the public base URL. */
  private static List<String> collect(String first) throws Exception {
    List<String> all = new ArrayList<>();
    String url = first;
    for (int pages = 0; url != null && pages < 20; pages++) {
      HttpResponse<byte[]> response = get(url);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = json(response);
      all.addAll(digests(body));
      @Nullable String next = body.has("next") ? body.path("next").asString() : null;
      if (next != null) {
        assertThat(next).startsWith("https://ofc.example/v1/definitions?");
        assertThat(response.headers().firstValue("Link")).hasValue("<" + next + ">; rel=\"next\"");
        url = next.substring("https://ofc.example".length());
      } else {
        assertThat(response.headers().firstValue("Link")).isEmpty();
        url = null;
      }
    }
    return all;
  }

  @Test
  void listsTheHeldDefinitionsSortedByIdWithoutAToken() throws Exception {
    HttpResponse<byte[]> response = get("/v1/definitions");
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json(response);
    List<String> ids = new ArrayList<>();
    body.path("items").forEach(item -> ids.add(item.path("id").asString()));
    assertThat(ids).isSorted();
    assertThat(digests(body))
        .containsExactly(
            catalogue.check1, catalogue.markup, catalogue.measure, catalogue.unlabelledDefinition);
    JsonNode first = body.path("items").get(0);
    assertThat(first.path("id").asString()).isEqualTo(CHECK);
    assertThat(first.path("version").asString()).isEqualTo("1");
    assertThat(first.path("name").asString()).isEqualTo("Check 1");
    assertThat(first.path("kind").asString()).isEqualTo("test");
    assertThat(first.path("href").asString())
        .isEqualTo("https://ofc.example/artifacts/sha256/" + catalogue.check1);
    assertThat(first.has("withdrawnAt")).isFalse();
    assertThat(body.has("next")).isFalse();
  }

  @Test
  void filtersCombineAndWithdrawnOnesAreIncludedOnRequest() throws Exception {
    assertThat(digests(json(get("/v1/definitions?kind=measurement"))))
        .containsExactly(catalogue.measure);
    assertThat(
            digests(
                json(
                    get(
                        "/v1/definitions?kind=test&prefix="
                            + PublicUrls.encode("https://defs.example/m")))))
        .containsExactly(catalogue.markup);
    assertThat(
            digests(
                json(get("/v1/definitions?kind=measurement&prefix=" + PublicUrls.encode(MARKUP)))))
        .isEmpty();
    JsonNode included =
        json(get("/v1/definitions?withdrawn=include&prefix=" + PublicUrls.encode(CHECK)));
    assertThat(digests(included)).containsExactly(catalogue.check1, catalogue.check2);
    assertThat(included.path("items").get(1).path("withdrawnAt").asString()).isNotEmpty();
    assertThat(digests(json(get("/v1/definitions?prefix=" + PublicUrls.encode(MEASURE)))))
        .containsExactly(catalogue.measure);
    // the deleted definition is never listed
    assertThat(digests(json(get("/v1/definitions?withdrawn=include"))))
        .doesNotContain(catalogue.gone);
  }

  @Test
  void pagesFollowTheNextLinks() throws Exception {
    assertThat(collect("/v1/definitions?limit=1"))
        .containsExactly(
            catalogue.check1, catalogue.markup, catalogue.measure, catalogue.unlabelledDefinition);
    assertThat(collect("/v1/definitions?withdrawn=include&limit=2"))
        .containsExactly(
            catalogue.check1,
            catalogue.check2,
            catalogue.markup,
            catalogue.measure,
            catalogue.unlabelledDefinition);
  }

  @Test
  void refusesInvalidParameters() throws Exception {
    problem("/v1/definitions?kind=other", "INVALID_FILTER");
    problem("/v1/definitions?kind=test&kind=test", "INVALID_FILTER");
    problem("/v1/definitions?prefix=", "INVALID_PREFIX");
    problem("/v1/definitions?prefix=" + "a".repeat(2049), "INVALID_PREFIX");
    problem("/v1/definitions?withdrawn=yes", "INVALID_WITHDRAWN");
    problem("/v1/definitions?limit=0", "INVALID_LIMIT");
    problem("/v1/definitions?limit=1001", "INVALID_LIMIT");
    problem("/v1/definitions?cursor=", "INVALID_CURSOR");
    problem("/v1/definitions?cursor=bm9wZQ", "INVALID_CURSOR");
    // a cursor of other filters
    JsonNode page = json(get("/v1/definitions?limit=1"));
    String next = page.path("next").asString();
    String cursor = next.substring(next.indexOf("cursor=") + "cursor=".length());
    problem("/v1/definitions?kind=test&limit=1&cursor=" + cursor, "INVALID_CURSOR");
  }

  private static void problem(String path, String code) throws Exception {
    HttpResponse<byte[]> response = get(path);
    assertThat(response.statusCode()).as(path).isEqualTo(400);
    assertThat(json(response).path("code").asString()).as(path).isEqualTo(code);
  }
}
