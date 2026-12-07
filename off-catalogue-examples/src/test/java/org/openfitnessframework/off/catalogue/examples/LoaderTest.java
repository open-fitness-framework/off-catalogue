package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PROJ-11 AC-5 to AC-7, EC-1, EC-2, EC-4 and AC-17: the loader against a fake OFC and the real test
 * gateway, with a clock that moves when the loader sleeps.
 */
class LoaderTest {

  /** A fake OFC: 201 for a new digest, 200 for a held one, or what {@code answer} says. */
  private static final class FakeOfc implements AutoCloseable {
    final HttpServer server;
    final Set<String> held = Collections.synchronizedSet(new HashSet<>());
    final List<String> posts = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger readyCalls = new AtomicInteger();
    volatile int readyAfter = 0;
    volatile Function<String, Integer> answer = path -> 0;
    volatile String problemCode = "PROBLEM";

    FakeOfc() throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext("/readyz", this::readyz);
      server.createContext("/v1/", this::post);
      server.start();
    }

    URI uri() {
      return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void readyz(HttpExchange exchange) throws IOException {
      try (exchange) {
        exchange.sendResponseHeaders(readyCalls.incrementAndGet() > readyAfter ? 200 : 503, -1);
      }
    }

    private void post(HttpExchange exchange) throws IOException {
      try (exchange) {
        byte[] body = exchange.getRequestBody().readAllBytes();
        String path = exchange.getRequestURI().getPath();
        String auth = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
        String digest = String.valueOf(exchange.getRequestHeaders().getFirst("Content-Digest"));
        assertThat(auth).startsWith("Bearer ");
        assertThat(digest)
            .isEqualTo("sha-256=:" + Base64.getEncoder().encodeToString(Es256.sha256(body)) + ":");
        posts.add(path + " " + exchange.getRequestHeaders().getFirst("Content-Type"));
        int status = answer.apply(path);
        if (status < 0) {
          return; // closes the connection without an answer
        }
        String hex = Examples.sha256(body);
        if (status == 0) {
          status = held.add(hex) ? 201 : 200;
        }
        byte[] response =
            status >= 400
                ? ("{\"type\":\"about:blank\",\"title\":\"t\",\"status\":"
                        + status
                        + ",\"code\":\""
                        + problemCode
                        + "\"}")
                    .getBytes(StandardCharsets.UTF_8)
                : "{}".getBytes(StandardCharsets.UTF_8);
        if (status == 503) {
          exchange.getResponseHeaders().set("Retry-After", "1");
        }
        exchange.sendResponseHeaders(status, response.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(response);
        }
      }
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }

  /** A clock moved by the loader's sleeps. */
  private static final class MovingClock extends Clock {
    Instant now = Instant.parse("2026-12-07T12:00:00Z");

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private FakeOfc ofc;
  private Gateway gateway;
  private final MovingClock clock = new MovingClock();
  private final ByteArrayOutputStream output = new ByteArrayOutputStream();

  @BeforeEach
  void start() throws Exception {
    ofc = new FakeOfc();
    gateway =
        Gateway.start(
            Gateway.settings(Map.of()),
            Clock.systemUTC(),
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
  }

  @AfterEach
  void stop() {
    ofc.close();
    gateway.close();
  }

  private URI tokenUrl() {
    return URI.create("http://127.0.0.1:" + gateway.port() + "/token");
  }

  private int run(Path examples, boolean expectUnchanged) {
    output.reset();
    Loader loader =
        new Loader(
            new Loader.Settings(
                ofc.uri(), tokenUrl(), examples, Duration.ofSeconds(30), expectUnchanged),
            new PrintStream(output, true, StandardCharsets.UTF_8),
            clock,
            d -> clock.now = clock.now.plus(d));
    return loader.run();
  }

  private int run(boolean expectUnchanged) {
    return run(Repository.examples(), expectUnchanged);
  }

  private String output() {
    return output.toString(StandardCharsets.UTF_8);
  }

  @Test
  void publishesDefinitionsThenProfilesThenReportsAndAgainUnchanged() {
    assertThat(run(false)).as(output()).isZero();
    assertThat(ofc.posts).hasSize(22);
    assertThat(ofc.posts.subList(0, 12))
        .allMatch(p -> p.equals("/v1/definitions application/json"));
    assertThat(ofc.posts.subList(12, 15)).allMatch(p -> p.equals("/v1/profiles application/json"));
    assertThat(ofc.posts.subList(15, 22)).allMatch(p -> p.equals("/v1/reports application/vc+jwt"));
    assertThat(output())
        .contains("12 definitions, 3 profiles and 7 reports published (22 stored, 0 unchanged)");

    // AC-6: again, every answer an identical re-submission
    assertThat(run(true)).as(output()).isZero();
    assertThat(output()).contains("(0 stored, 22 unchanged)").doesNotContain("stored   ");
  }

  @Test
  void expectUnchangedFailsOnANewArtifact() {
    assertThat(run(true)).isEqualTo(1);
    assertThat(output())
        .contains("FAILED: appendix-a/definitions/")
        .contains("stored as new (201), expected an identical re-submission (200)");
  }

  @Test
  void aRefusedArtifactStopsTheLoaderNamingFileAndCode() {
    ofc.answer = path -> path.equals("/v1/profiles") ? 422 : 0;
    ofc.problemCode = "INVALID_PROFILE";
    assertThat(run(false)).isEqualTo(1);
    assertThat(output())
        .contains("FAILED: appendix-a/profile.json: refused with HTTP 422 INVALID_PROFILE");
    assertThat(ofc.posts).hasSize(13);
  }

  @Test
  void aTemporaryFailureIsRetriedWithinTheTimeLimit() {
    AtomicInteger reports = new AtomicInteger();
    ofc.answer = path -> path.equals("/v1/reports") && reports.incrementAndGet() <= 2 ? 503 : 0;
    ofc.problemCode = "ISSUER_JWKS_UNAVAILABLE";
    assertThat(run(false)).as(output()).isZero();
    assertThat(output()).contains("503 ISSUER_JWKS_UNAVAILABLE, retrying");
  }

  @Test
  void anIssuerThatStaysUnavailableIsNamedAfterTheTimeLimit() {
    ofc.answer = path -> path.equals("/v1/reports") ? 503 : 0;
    ofc.problemCode = "ISSUER_JWKS_UNAVAILABLE";
    assertThat(run(false)).isEqualTo(1);
    assertThat(output())
        .contains(
            "FAILED: appendix-a/report.credential.json: refused with HTTP 503"
                + " ISSUER_JWKS_UNAVAILABLE (issuer https://validator.example/issuer) after"
                + " retrying until the time limit");
  }

  @Test
  void waitsForReadyzAndNamesTheStepWhenItNeverComes() {
    ofc.readyAfter = 3;
    assertThat(run(false)).as(output()).isZero();
    assertThat(ofc.readyCalls.get()).isGreaterThanOrEqualTo(4);

    ofc.readyAfter = Integer.MAX_VALUE;
    assertThat(run(false)).isEqualTo(1);
    assertThat(output()).contains("FAILED: step readyz:").contains("not ready within 30 s");
  }

  @Test
  void aReportWithoutThePinnedDigestFailsBeforeAnythingIsSent(@TempDir Path temp)
      throws IOException {
    Path copy = temp.resolve("examples");
    try (Stream<Path> walk = Files.walk(Repository.examples())) {
      for (Path source : walk.toList()) {
        Path target = copy.resolve(Repository.examples().relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(target);
        } else {
          Files.copy(source, target);
        }
      }
    }
    Path credential =
        copy.resolve("tree-vitality-orthoimagery/reports/frsl-2026-117.credential.json");
    String text = Files.readString(credential, StandardCharsets.UTF_8);
    Files.writeString(
        credential,
        text.replace("2026-11-25T09:00:00Z", "2026-11-25T09:00:01Z"),
        StandardCharsets.UTF_8);
    assertThat(run(copy, false)).isEqualTo(1);
    assertThat(output())
        .contains("FAILED: tree-vitality-orthoimagery/reports/frsl-2026-117.credential.json:")
        .contains("the example pins")
        .contains("nothing was ingested");
    assertThat(ofc.posts).isEmpty();
  }

  @Test
  void aBrokenExampleIsNamed(@TempDir Path temp) {
    assertThat(run(temp, false)).isEqualTo(1);
    assertThat(output()).contains("FAILED: examples: no examples");
  }

  @Test
  void noGatewayNamesTheTokenStep() {
    gateway.close();
    assertThat(run(false)).isEqualTo(1);
    assertThat(output()).contains("FAILED: step token:");
  }

  @Test
  void noOfcNamesTheFile() {
    ofc.answer = path -> -1;
    assertThat(run(false)).isEqualTo(1);
    assertThat(output())
        .contains("FAILED: appendix-a/definitions/")
        .contains("no answer from the OFC");
  }

  @Test
  void theOutputSaysNothingAboutValidityTrustOrFitness() {
    assertThat(run(false)).isZero();
    Pattern wording =
        Pattern.compile("\\b(valid|validity|verified|trusted|trustworthy|fit|fitness)\\b");
    // the loader's own words; file names and URIs are the examples' (e.g. aoi-valid-coverage)
    String words = output().replaceAll("\\S*/\\S*", "").toLowerCase(java.util.Locale.ROOT);
    assertThat(wording.matcher(words).find()).as(output()).isFalse();
  }

  @Test
  void problemCodesAreReadOrMissing() {
    assertThat(Loader.problemCode("{\"code\":\"X\"}".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("X");
    assertThat(Loader.problemCode("{\"code\":1}".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("(no problem code)");
    assertThat(Loader.problemCode("<html>".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("(no problem code)");
  }

  @Test
  void settingsFromTheEnvironment() {
    Loader.Settings defaults = Loader.settings(Map.of());
    assertThat(defaults.ofc()).hasToString("http://ofc:8080");
    assertThat(defaults.tokenUrl()).hasToString("http://gateway:8099/token");
    assertThat(defaults.examples()).isEqualTo(Path.of("/examples"));
    assertThat(defaults.timeLimit()).isEqualTo(Duration.ofMinutes(2));
    assertThat(defaults.expectUnchanged()).isFalse();
    Loader.Settings set =
        Loader.settings(Map.of("OFC_LOADER_EXPECT", "unchanged", "OFC_LOADER_TIMEOUT", "5"));
    assertThat(set.expectUnchanged()).isTrue();
    assertThat(set.timeLimit()).isEqualTo(Duration.ofSeconds(5));
  }
}
