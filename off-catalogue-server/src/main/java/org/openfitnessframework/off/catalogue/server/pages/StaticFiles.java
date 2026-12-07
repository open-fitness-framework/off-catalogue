package org.openfitnessframework.off.catalogue.server.pages;

import io.javalin.config.RoutesConfig;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The files under {@code /static/} (PROJ-15 AC-3): the style sheet, the web fonts with their OFL
 * texts and the OFF logo mark with its licence notice, read once from the classpath. Only these
 * files are served; nothing else of the classpath is reachable.
 */
final class StaticFiles {

  /** Path below {@code /static/} → media type. */
  static final Map<String, String> FILES = new LinkedHashMap<>();

  static {
    FILES.put("ofc.css", "text/css; charset=utf-8");
    FILES.put("logo.svg", "image/svg+xml");
    FILES.put("LOGO-LICENSE.txt", "text/plain; charset=utf-8");
    FILES.put("fonts/bricolage-grotesque-700.woff2", "font/woff2");
    FILES.put("fonts/schibsted-grotesk-400-600.woff2", "font/woff2");
    FILES.put("fonts/OFL-Bricolage-Grotesque.txt", "text/plain; charset=utf-8");
    FILES.put("fonts/OFL-Schibsted-Grotesk.txt", "text/plain; charset=utf-8");
    FILES.put("fonts/README.txt", "text/plain; charset=utf-8");
  }

  private StaticFiles() {}

  /**
   * Registers one route per file.
   *
   * @param routes the server's routes
   */
  static void register(RoutesConfig routes) {
    FILES.forEach((path, mediaType) -> {
      byte[] bytes = read(path);
      routes.get(
          "/static/" + path,
          ctx -> {
            PageRoutes.securityHeaders(ctx);
            ctx.header("Cache-Control", "public, max-age=3600");
            ctx.status(200).contentType(mediaType).result(bytes.clone());
          });
    });
  }

  private static byte[] read(String path) {
    try (InputStream in = StaticFiles.class.getResourceAsStream("/static/" + path)) {
      if (in == null) {
        throw new IllegalStateException("Missing static file " + path);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
