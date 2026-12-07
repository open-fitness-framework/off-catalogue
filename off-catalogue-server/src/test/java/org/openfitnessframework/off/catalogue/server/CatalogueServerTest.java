package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.javalin.Javalin;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.LogEvents;
import org.openfitnessframework.off.catalogue.health.ComponentDownException;
import org.openfitnessframework.off.catalogue.health.HealthCheck;
import org.openfitnessframework.off.catalogue.health.HealthChecks;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The health endpoints (PROJ-3) and the OpenAPI document on the running server. */
class CatalogueServerTest {

  private static final OpenApiContract CONTRACT =
      new OpenApiContract(OpenApiDocument.load().json());
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Generated per test run, never a fixed value. */
  private final String token = "health-" + java.util.UUID.randomUUID();

  /** A component whose outcome the test sets. */
  static final class Switchable implements HealthCheck {
    private final String name;
    private final boolean critical;
    volatile @Nullable String error;
    volatile @Nullable CountDownLatch hang;

    Switchable(String name, boolean critical) {
      this.name = name;
      this.critical = critical;
    }

    @Override
    public String name() {
      return name;
    }

    @Override
    public boolean critical() {
      return critical;
    }

    @Override
    public void check() throws ComponentDownException {
      CountDownLatch latch = hang;
      if (latch != null) {
        try {
          latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      String cause = error;
      if (cause != null) {
        throw new ComponentDownException(cause);
      }
    }
  }

  private final Switchable db = new Switchable("db", true);
  private final Switchable storage = new Switchable("storage", true);
  private final Switchable jwks = new Switchable("gateway-jwks", false);
  private HealthChecks checks = new HealthChecks(List.of());
  private Javalin app = Javalin.create();
  private ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void start() {
    logs.start();
    ((Logger) LoggerFactory.getLogger("org.openfitnessframework")).addAppender(logs);
    app = start(List.of(db, storage, jwks), HealthToken.of(token));
  }

  private Javalin start(List<HealthCheck> components, HealthToken healthToken) {
    // No cache: every request sees the current state
    checks = new HealthChecks(components, HealthChecks.TIMEOUT, Duration.ZERO, System::nanoTime);
    return CatalogueServer.create(
            "127.0.0.1",
            0,
            new HealthRoutes(checks, healthToken, new BuildInfo("1.2.3", "abc1234")),
            OpenApiDocument.load())
        .start();
  }

  @AfterEach
  void stop() {
    ((Logger) LoggerFactory.getLogger("org.openfitnessframework")).detachAppender(logs);
    for (Switchable check : List.of(db, storage, jwks)) {
      CountDownLatch latch = check.hang;
      if (latch != null) {
        latch.countDown();
      }
    }
    app.stop();
    checks.close();
  }

  private HttpResponse<String> get(String path, @Nullable String authorization)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path))
            .timeout(Duration.ofSeconds(10))
            .GET();
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    HttpResponse<String> response =
        CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(
            CONTRACT.validate(
                "GET",
                path,
                response.statusCode(),
                response.headers(),
                response.body().getBytes(StandardCharsets.UTF_8)))
        .isEmpty();
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    return response;
  }

  private HttpResponse<String> health() throws IOException, InterruptedException {
    return get("/health", "Bearer " + token);
  }

  @Test
  void livezIsUpEvenWhenEveryComponentIsDown() throws IOException, InterruptedException {
    db.error = "database error (SQL state 08001)";
    storage.error = "S3 not reachable";
    HttpResponse<String> response = get("/livez", null);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"up\"}");
    assertThat(response.headers().firstValue("Content-Type"))
        .get()
        .asString()
        .startsWith("application/json");
  }

  @Test
  void readyzFollowsTheCriticalComponentsWithoutDetails() throws IOException, InterruptedException {
    assertThat(get("/readyz", null).statusCode()).isEqualTo(200);

    jwks.error = "no gateway JWKS copy younger than the max age";
    HttpResponse<String> degraded = get("/readyz", null);
    assertThat(degraded.statusCode()).isEqualTo(200);
    assertThat(degraded.body()).isEqualTo("{\"status\":\"up\"}");

    db.error = "migration 4 not applied";
    HttpResponse<String> down = get("/readyz", null);
    assertThat(down.statusCode()).isEqualTo(503);
    assertThat(down.body()).isEqualTo("{\"status\":\"down\"}");

    db.error = null;
    storage.error = "S3 error AccessDenied (HTTP 403)";
    assertThat(get("/readyz", null).body()).isEqualTo("{\"status\":\"down\"}");
  }

  @Test
  void healthRefusesMissingAndWrongTokensWithoutDetails() throws IOException, InterruptedException {
    for (String authorization :
        new String[] {
          null,
          "",
          "Bearer",
          "Bearer ",
          "Bearer wrong",
          "Basic " + token,
          token,
          "Bearer " + token + "x"
        }) {
      HttpResponse<String> response = get("/health", authorization);
      assertThat(response.statusCode()).as(String.valueOf(authorization)).isEqualTo(401);
      assertThat(response.body()).isEmpty();
      assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }
    // The scheme is case-insensitive
    assertThat(get("/health", "bearer " + token).statusCode()).isEqualTo(200);
  }

  @Test
  void healthIsClosedWithoutAConfiguredToken() throws IOException, InterruptedException {
    app.stop();
    checks.close();
    app = start(List.of(db, storage), HealthToken.none());

    assertThat(get("/health", "Bearer " + token).statusCode()).isEqualTo(401);
    assertThat(get("/health", "Bearer ").statusCode()).isEqualTo(401);
  }

  @Test
  void healthNamesVersionCommitAndEveryComponent() throws IOException, InterruptedException {
    HttpResponse<String> response = health();

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("status").asString()).isEqualTo("up");
    assertThat(body.path("version").asString()).isEqualTo("1.2.3");
    assertThat(body.path("commit").asString()).isEqualTo("abc1234");
    assertThat(body.path("checks").propertyNames())
        .containsExactlyInAnyOrder("db", "storage", "gateway-jwks");
    JsonNode dbCheck = body.path("checks").path("db");
    assertThat(dbCheck.path("status").asString()).isEqualTo("up");
    assertThat(dbCheck.path("critical").asBoolean()).isTrue();
    assertThat(dbCheck.path("latencyMs").isIntegralNumber()).isTrue();
    assertThat(dbCheck.has("error")).isFalse();
    assertThat(body.path("checks").path("gateway-jwks").path("critical").asBoolean()).isFalse();
  }

  @Test
  void healthLeavesOutComponentsThatAreNotConfigured() throws IOException, InterruptedException {
    app.stop();
    checks.close();
    app = start(List.of(db, storage), HealthToken.of(token));

    JsonNode body = JSON.readTree(health().body());
    assertThat(body.path("checks").propertyNames()).containsExactlyInAnyOrder("db", "storage");
  }

  @Test
  void aNonCriticalComponentDownIsDegradedWith200() throws IOException, InterruptedException {
    jwks.error = "no gateway JWKS copy younger than the max age";

    HttpResponse<String> response = health();

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("status").asString()).isEqualTo("degraded");
    JsonNode check = body.path("checks").path("gateway-jwks");
    assertThat(check.path("status").asString()).isEqualTo("down");
    assertThat(check.path("error").asString())
        .isEqualTo("no gateway JWKS copy younger than the max age");
    assertThat(check.has("latencyMs")).isFalse();
  }

  @Test
  void aCriticalComponentDownIsDownWith503() throws IOException, InterruptedException {
    storage.error = "S3 error AccessDenied (HTTP 403)";
    jwks.error = "no gateway JWKS copy younger than the max age";

    HttpResponse<String> response = health();

    assertThat(response.statusCode()).isEqualTo(503);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("status").asString()).isEqualTo("down");
    assertThat(body.path("checks").path("storage").path("error").asString())
        .isEqualTo("S3 error AccessDenied (HTTP 403)");
  }

  @Test
  void aHangingComponentIsATimeoutAndTheEndpointsAnswerWithinFiveSeconds() throws Exception {
    db.hang = new CountDownLatch(1);

    long start = System.nanoTime();
    HttpResponse<String> response = health();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    assertThat(response.statusCode()).isEqualTo(503);
    JsonNode check = JSON.readTree(response.body()).path("checks").path("db");
    assertThat(check.path("status").asString()).isEqualTo("down");
    assertThat(check.path("error").asString()).isEqualTo("timeout");

    long ready = System.nanoTime();
    assertThat(get("/readyz", null).statusCode()).isEqualTo(503);
    assertThat(Duration.ofNanos(System.nanoTime() - ready)).isLessThan(Duration.ofSeconds(5));
  }

  @Test
  void theTokenNeverAppearsInResponsesOrLogs() throws IOException, InterruptedException {
    storage.error = "S3 error AccessDenied (HTTP 403)";
    get("/health", "Bearer wrong-" + token);
    HttpResponse<String> response = health();

    assertThat(response.body()).doesNotContain(token);
    assertThat(response.headers().map().toString()).doesNotContain(token);
    assertThat(logs.list)
        .isNotEmpty()
        .allSatisfy(event -> assertThat(LogEvents.text(event)).doesNotContain(token));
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
