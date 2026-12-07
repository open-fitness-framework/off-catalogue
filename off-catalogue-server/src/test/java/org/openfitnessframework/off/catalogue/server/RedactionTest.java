package org.openfitnessframework.off.catalogue.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.server.logging.CapturedLines;
import org.openfitnessframework.off.catalogue.server.logging.EventCatalogueTest;

/**
 * PROJ-13 AC-10 (requests): uploads, a publication, ingests and an unexpected error with known
 * values; no log line contains the gateway token, a body, the report payload or a query string,
 * only the scheme, host and path of URLs. {@code ServeRedactionTest} covers the configured secrets.
 */
class RedactionTest {

  @TempDir Path blobs;
  @TempDir Path temp;

  @Test
  void noLineContainsATokenBodyPayloadOrQueryString() throws Exception {
    String marker = UUID.randomUUID().toString().replace("-", "");
    String bodyValue = "upload-body-" + marker;
    String queryValue = "query-value-" + marker;
    String definitionValue = "definition-body-" + marker;
    String reportId = "https://issuer.test/reports/payload-" + marker;
    String failingBody = "failing-body-" + marker;
    try (ObservedCatalogue catalogue = new ObservedCatalogue(blobs, temp);
        CapturedLines lines = CapturedLines.start(Level.DEBUG)) {
      String token = catalogue.token("publisher-r");
      byte[] report = catalogue.report(reportId);
      byte[] unknownIssuerReport =
          TestReports.sign(
              catalogue.key,
              TestReports.payload(
                  "https://other-issuer.test/jwks?token=" + queryValue, reportId + "-2", 1));

      assertThat(
              catalogue
                  .upload(
                      "publisher-r",
                      "artifactType=codelist&id=https://example.org/codelists/" + queryValue,
                      ("{\"v\":\"" + bodyValue + "\"}").getBytes(StandardCharsets.UTF_8))
                  .statusCode())
          .isEqualTo(201);
      assertThat(
              catalogue
                  .publishDefinition(
                      "publisher-r",
                      ObservedCatalogue.measurement(
                          "https://example.org/definitions/" + definitionValue, "1.0"))
                  .statusCode())
          .isEqualTo(201);
      assertThat(catalogue.ingest("publisher-r", report).statusCode()).isEqualTo(201);
      assertThat(catalogue.ingest("publisher-r", unknownIssuerReport).statusCode()).isIn(422, 503);
      assertThat(
              catalogue
                  .send(
                      "POST",
                      "/v1/reports?access_token=" + queryValue,
                      report,
                      "Authorization",
                      "Bearer " + token,
                      "Content-Type",
                      "application/vc+jwt")
                  .statusCode())
          .isEqualTo(401);
      assertThat(catalogue.get("/v1/artifacts?id=" + queryValue).statusCode()).isIn(400, 404);
      catalogue.explode = true;
      assertThat(
              catalogue
                  .upload(
                      "publisher-r",
                      "artifactType=evidence",
                      failingBody.getBytes(StandardCharsets.UTF_8))
                  .statusCode())
          .isEqualTo(500);

      // AC-9 at run time: every event written is in the catalogue
      assertThat(lines.json())
          .extracting(n -> n.path("event").asString())
          .isSubsetOf(EventCatalogueTest.catalogue());
      List<String> all = lines.lines();
      String joined = String.join("", all);
      assertThat(all).isNotEmpty();
      assertThat(joined)
          .doesNotContain(token)
          .doesNotContain(token.substring(token.lastIndexOf('.') + 1))
          .doesNotContain(marker)
          .doesNotContain(new String(report, StandardCharsets.US_ASCII))
          .doesNotContain("?")
          .contains("\"event\":\"request.failed\"")
          .contains("\"event\":\"report.ingested\"")
          .contains("\"event\":\"definition.published\"")
          .contains("\"event\":\"artifact.uploaded\"")
          // Scheme, host and path only
          .contains("\"issuer\":\"https://other-issuer.test/jwks\"");
    }
  }
}
