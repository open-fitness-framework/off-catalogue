package org.openfitnessframework.off.catalogue.server.pages;

import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;

/** Renders the precompiled jte templates of {@code src/main/jte} (HTML, escaped by default). */
public final class PageRenderer {

  private final TemplateEngine engine = TemplateEngine.createPrecompiled(ContentType.Html);

  /**
   * Renders a template with its one parameter.
   *
   * @param template the template name, e.g. {@code profiles.jte}
   * @param page the parameter {@code page}
   * @return the HTML
   */
  public String render(String template, Object page) {
    StringOutput out = new StringOutput();
    engine.render(template, page, out);
    return out.toString();
  }
}
