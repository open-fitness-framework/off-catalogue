package org.openfitnessframework.off.catalogue.examples;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Loads the vendored examples into an OFC through its public API: waits for {@code /readyz}, signs
 * every report and checks its digest against the pinned one before anything is sent, then publishes
 * the definitions and profiles and ingests the reports with a test gateway token.
 *
 * <p>Answers {@code 201} (stored) and {@code 200} (an identical re-submission) are accepted, so
 * running it again is safe. A {@code 503} is retried until the time limit. Anything else stops it
 * with exit code 1, naming the file and the problem code. With {@code expectUnchanged} every answer
 * must be {@code 200}.
 */
public final class Loader {

  /** What the loader needs. */
  public record Settings(
      URI ofc, URI tokenUrl, Path examples, Duration timeLimit, boolean expectUnchanged) {}

  /** Sleeps between retries; replaced in tests. */
  public interface Sleeper {
    /** Sleeps for the duration. */
    void sleep(Duration duration) throws InterruptedException;
  }

  private static final Duration POLL = Duration.ofSeconds(1);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

  private final Settings settings;
  private final PrintStream out;
  private final Clock clock;
  private final Sleeper sleeper;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private Instant deadline = Instant.EPOCH;

  /** Creates a loader. */
  public Loader(Settings settings, PrintStream out, Clock clock, Sleeper sleeper) {
    this.settings = settings;
    this.out = out;
    this.clock = clock;
    this.sleeper = sleeper;
  }

  /** Runs the loader; returns the exit code (0 when everything was accepted). */
  public int run() {
    deadline = clock.instant().plus(settings.timeLimit());
    try {
      Examples examples = Examples.read(settings.examples());
      List<Signed> reports = sign(examples);
      waitUntilReady();
      int stored = 0;
      int unchanged = 0;
      List<Upload> uploads = new ArrayList<>();
      for (Examples.Document definition : examples.definitions()) {
        uploads.add(
            new Upload(
                "/v1/definitions",
                "application/json",
                definition.bytes(),
                definition.name(),
                definition.digest(),
                ""));
      }
      for (Examples.Document profile : examples.profiles()) {
        uploads.add(
            new Upload(
                "/v1/profiles",
                "application/json",
                profile.bytes(),
                profile.name(),
                profile.digest(),
                ""));
      }
      for (Signed report : reports) {
        uploads.add(
            new Upload(
                "/v1/reports",
                "application/vc+jwt",
                report.jws(),
                report.report().name(),
                report.report().digest(),
                report.report().issuer()));
      }
      for (Upload upload : uploads) {
        if (send(upload)) {
          stored++;
        } else {
          unchanged++;
        }
      }
      out.printf(
          "loader: done: %d definitions, %d profiles and %d reports published (%d stored, %d"
              + " unchanged)%n",
          examples.definitions().size(),
          examples.profiles().size(),
          reports.size(),
          stored,
          unchanged);
      return 0;
    } catch (LoadException e) {
      out.println("loader: FAILED: " + e.getMessage());
      return 1;
    } catch (Examples.ExampleException | Json.JsonException e) {
      out.println("loader: FAILED: examples: " + e.getMessage());
      return 1;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      out.println("loader: FAILED: interrupted");
      return 1;
    }
  }

  @SuppressWarnings("ArrayRecordComponent") // the bytes are never changed or compared
  private record Signed(Examples.Report report, byte[] jws) {}

  @SuppressWarnings("ArrayRecordComponent") // the bytes are never changed or compared
  private record Upload(
      String path, String mediaType, byte[] body, String file, String digest, String issuer) {}

  /** Signs every report and checks its digest before anything is ingested (EC-4). */
  private List<Signed> sign(Examples examples) {
    List<Signed> signed = new ArrayList<>();
    for (Examples.Report report : examples.reports()) {
      byte[] jws = report.sign();
      String digest = Examples.sha256(jws);
      if (!digest.equals(report.digest())) {
        throw new LoadException(
            report.name()
                + ": signed report has digest "
                + digest
                + ", the example pins "
                + report.digest()
                + "; nothing was ingested");
      }
      signed.add(new Signed(report, jws));
    }
    out.printf(
        "loader: %d reports signed with their test keys, digests as pinned%n", signed.size());
    return signed;
  }

  /** Waits for {@code GET /readyz} answering {@code 200} within the time limit (EC-1). */
  private void waitUntilReady() throws InterruptedException {
    URI readyz = settings.ofc().resolve("/readyz");
    String last = "no answer";
    while (true) {
      try {
        HttpResponse<Void> response =
            http.send(
                HttpRequest.newBuilder(readyz).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() == 200) {
          out.println("loader: the OFC is ready");
          return;
        }
        last = "HTTP " + response.statusCode();
      } catch (IOException e) {
        last = "no connection";
      }
      if (!clock.instant().plus(POLL).isBefore(deadline)) {
        throw new LoadException(
            "step readyz: the OFC at "
                + readyz
                + " was not ready within "
                + settings.timeLimit().toSeconds()
                + " s ("
                + last
                + ")");
      }
      sleeper.sleep(POLL);
    }
  }

  /** Sends one artifact; true when stored as new, false when unchanged. */
  private boolean send(Upload upload) throws InterruptedException {
    String digestHeader =
        "sha-256=:" + Base64.getEncoder().encodeToString(Es256.sha256(upload.body())) + ":";
    while (true) {
      String token = token();
      HttpResponse<byte[]> response;
      try {
        response =
            http.send(
                HttpRequest.newBuilder(settings.ofc().resolve(upload.path()))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", upload.mediaType())
                    .header("Content-Digest", digestHeader)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(upload.body()))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray());
      } catch (IOException e) {
        throw new LoadException(
            upload.file() + ": no answer from the OFC (" + e.getClass().getSimpleName() + ")");
      }
      int status = response.statusCode();
      if (status == 201 || status == 200) {
        if (settings.expectUnchanged() && status == 201) {
          throw new LoadException(
              upload.file() + ": stored as new (201), expected an identical re-submission (200)");
        }
        out.printf(
            "loader: %s %s (sha-256 %s)%n",
            status == 201 ? "stored   " : "unchanged", upload.file(), upload.digest());
        return status == 201;
      }
      String code = problemCode(response.body());
      if (status == 503 && clock.instant().plus(retryAfter(response)).isBefore(deadline)) {
        out.printf("loader: %s: 503 %s, retrying%n", upload.file(), code);
        sleeper.sleep(retryAfter(response));
        continue;
      }
      String issuer = upload.issuer().isEmpty() ? "" : " (issuer " + upload.issuer() + ")";
      throw new LoadException(
          upload.file()
              + ": refused with HTTP "
              + status
              + " "
              + code
              + issuer
              + (status == 503 ? " after retrying until the time limit" : ""));
    }
  }

  private String token() throws InterruptedException {
    while (true) {
      try {
        HttpResponse<String> response =
            http.send(
                HttpRequest.newBuilder(settings.tokenUrl())
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 200 && !response.body().isBlank()) {
          return response.body().strip();
        }
      } catch (IOException e) {
        // the gateway may still be starting; retried below
      }
      if (!clock.instant().plus(POLL).isBefore(deadline)) {
        throw new LoadException(
            "step token: no token from the test gateway at "
                + settings.tokenUrl()
                + " within the time limit");
      }
      sleeper.sleep(POLL);
    }
  }

  private static Duration retryAfter(HttpResponse<?> response) {
    long seconds =
        response
            .headers()
            .firstValue("Retry-After")
            .map(value -> {
              try {
                return Long.parseLong(value.strip());
              } catch (NumberFormatException e) {
                return 1L;
              }
            })
            .orElse(1L);
    return Duration.ofSeconds(Math.max(1, Math.min(seconds, 5)));
  }

  /** The {@code code} of a problem response, or {@code (no problem code)}. */
  static String problemCode(byte[] body) {
    try {
      Map<String, Object> problem = Json.object(Json.parse(body), "problem");
      return Json.member(problem, "code")
          .filter(String.class::isInstance)
          .map(String.class::cast)
          .orElse("(no problem code)");
    } catch (RuntimeException e) {
      return "(no problem code)";
    }
  }

  /** The loader failed; the message names the step or file and the problem. */
  static final class LoadException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    LoadException(String message) {
      super(message);
    }
  }

  /** The settings from the environment, with the example environment's defaults. */
  static Settings settings(Map<String, String> env) {
    return new Settings(
        URI.create(env.getOrDefault("OFC_URL", "http://ofc:8080")),
        URI.create(env.getOrDefault("OFC_GATEWAY_TOKEN_URL", "http://gateway:8099/token")),
        Path.of(env.getOrDefault("OFC_EXAMPLES_DIR", "/examples")),
        Duration.ofSeconds(Long.parseLong(env.getOrDefault("OFC_LOADER_TIMEOUT", "120"))),
        "unchanged".equals(env.getOrDefault("OFC_LOADER_EXPECT", "")));
  }

  /**
   * Runs the loader of the example environment. Environment: {@code OFC_URL}, {@code
   * OFC_GATEWAY_TOKEN_URL}, {@code OFC_EXAMPLES_DIR}, {@code OFC_LOADER_TIMEOUT} (seconds, default
   * 120) and {@code OFC_LOADER_EXPECT} ({@code unchanged}: every answer must be {@code 200}).
   */
  public static void main(String[] args) {
    Loader loader =
        new Loader(settings(System.getenv()), System.out, Clock.systemUTC(), d -> Thread.sleep(d));
    System.exit(loader.run());
  }
}
