package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CatalogueServerTest {

  private final AtomicBoolean ready = new AtomicBoolean(true);
  private Javalin app = Javalin.create();

  @BeforeEach
  void start() {
    app = CatalogueServer.create("127.0.0.1", 0, ready::get, OpenApiDocument.load()).start();
  }

  @AfterEach
  void stop() {
    app.stop();
  }

  @Test
  void livezIsUpEvenWhenNotReady() throws IOException, InterruptedException {
    ready.set(false);
    HttpResponse<String> response = Http.get(app.port(), "/livez");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"up\"}");
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    assertThat(response.headers().firstValue("Content-Type"))
        .get()
        .asString()
        .startsWith("application/json");
  }

  @Test
  void readyzFollowsTheReadiness() throws IOException, InterruptedException {
    assertThat(Http.get(app.port(), "/readyz").statusCode()).isEqualTo(200);

    ready.set(false);
    HttpResponse<String> down = Http.get(app.port(), "/readyz");
    assertThat(down.statusCode()).isEqualTo(503);
    assertThat(down.body()).isEqualTo("{\"status\":\"down\"}");
  }

  @Test
  void servesTheOpenApiDocumentAsJson() throws IOException, InterruptedException {
    HttpResponse<String> response = Http.get(app.port(), "/openapi.json");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .get()
        .asString()
        .startsWith("application/json");
    assertThat(OpenApiDocumentTest.validateAgainstOpenApi31(response.body())).isEmpty();
  }
}
