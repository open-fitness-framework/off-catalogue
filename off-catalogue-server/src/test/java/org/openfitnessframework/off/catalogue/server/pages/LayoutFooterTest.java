package org.openfitnessframework.off.catalogue.server.pages;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.server.PublicUrls;

/** The operator details in the page footer (PROJ-15 AC-20, EC-9), and the public base URL. */
class LayoutFooterTest {

  private static final PageRenderer RENDERER = new PageRenderer();

  private static String home(OperatorSettings operator, PublicUrls urls) {
    return RENDERER.render(
        "home.jte", new Views.HomeView(new Layout("Home", null, operator, urls)));
  }

  @Test
  void everySetDetailIsInTheFooterEscaped() {
    String html =
        home(
            OperatorSettings.of(
                "Lab <b>&</b>",
                "https://lab.example/?a=1&b=2",
                "contact@lab.example",
                "https://lab.example/legal",
                "https://lab.example/privacy"),
            PublicUrls.relative());
    assertThat(html)
        .contains("class=\"operator\"")
        .contains("Operated by")
        .contains("<a href=\"https://lab.example/?a=1&amp;b=2\">Lab &lt;b&gt;&amp;&lt;/b&gt;</a>")
        .contains("href=\"mailto:contact@lab.example\">contact@lab.example</a>")
        .contains("<a href=\"https://lab.example/legal\">Legal notice</a>")
        .contains("<a href=\"https://lab.example/privacy\">Privacy</a>")
        .doesNotContain("<b>");
  }

  @Test
  void aNameWithoutUrlIsText() {
    String html = home(OperatorSettings.of("Lab", null, null, null, null), PublicUrls.relative());
    assertThat(html)
        .containsPattern("<p>Operated by\\s+Lab\\s*</p>")
        .doesNotContain("Legal notice");
  }

  @Test
  void aUrlWithoutNameIsShownAsTheOperator() {
    String html =
        home(
            OperatorSettings.of(null, "https://lab.example/", null, null, null),
            PublicUrls.relative());
    assertThat(html).contains("Operator: <a href=\"https://lab.example/\">");
  }

  @Test
  void withoutDetailsTheFooterHasNoOperatorPart() {
    String html = home(OperatorSettings.none(), PublicUrls.relative());
    assertThat(html).doesNotContain("class=\"operator\"", "Operated by", "Contact:");
  }

  @Test
  void aBaseUrlMakesTheLinksAbsolute() {
    String html = home(OperatorSettings.none(), PublicUrls.of("https://ofc.example"));
    assertThat(html)
        .contains("href=\"https://ofc.example/static/ofc.css\"")
        .contains("href=\"https://ofc.example/profiles\"")
        .contains("href=\"https://ofc.example/dcat\"");
  }
}
