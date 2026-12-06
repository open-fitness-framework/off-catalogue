package org.openfitnessframework.off.catalogue.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.contract.OpenApiContract;

/** Calls the OFC and validates every response against its served OpenAPI document (AC-26). */
final class Api {

  static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private static @Nullable OpenApiContract contract;

  private Api() {}

  static synchronized OpenApiContract contract() throws IOException, InterruptedException {
    OpenApiContract existing = contract;
    if (existing == null) {
      HttpResponse<byte[]> document =
          CLIENT.send(
              HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + "/openapi.json"))
                  .timeout(Duration.ofSeconds(10))
                  .build(),
              HttpResponse.BodyHandlers.ofByteArray());
      assertThat(document.statusCode()).isEqualTo(200);
      existing = new OpenApiContract(document.body());
      contract = existing;
    }
    return existing;
  }

  /** Sends a request and checks the response against the OpenAPI document. */
  static HttpResponse<byte[]> send(String method, String pathAndQuery, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + pathAndQuery))
            .timeout(Duration.ofSeconds(60))
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (headers.length > 0) {
      builder.headers(headers);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    validate(method, pathAndQuery, response);
    return response;
  }

  static void validate(String method, String pathAndQuery, HttpResponse<byte[]> response)
      throws IOException, InterruptedException {
    List<String> errors =
        contract()
            .validate(
                method,
                URI.create(pathAndQuery).getRawPath(),
                response.statusCode(),
                response.headers(),
                response.body());
    assertThat(errors).as("OpenAPI contract of %s %s", method, pathAndQuery).isEmpty();
  }

  /** Sends a POST with the given body and checks the response against the OpenAPI document. */
  static HttpResponse<byte[]> post(
      String pathAndQuery, HttpRequest.BodyPublisher body, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(TestEnvironment.baseUrl() + pathAndQuery))
            .timeout(Duration.ofMinutes(5))
            .POST(body);
    if (headers.length > 0) {
      builder.headers(headers);
    }
    HttpResponse<byte[]> response =
        CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    validate("POST", pathAndQuery, response);
    return response;
  }

  static HttpResponse<byte[]> get(String pathAndQuery, String... headers)
      throws IOException, InterruptedException {
    return send("GET", pathAndQuery, headers);
  }
}
