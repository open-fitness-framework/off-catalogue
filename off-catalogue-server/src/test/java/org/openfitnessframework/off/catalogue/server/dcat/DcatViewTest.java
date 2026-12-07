package org.openfitnessframework.off.catalogue.server.dcat;

import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.util.Models;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.server.CatalogueServer;
import org.openfitnessframework.off.catalogue.server.OpenApiDocument;
import org.openfitnessframework.off.catalogue.server.TestHealth;
import org.openfitnessframework.off.catalogue.server.pages.OperatorSettings;

/** {@code GET /dcat} (PROJ-15 AC-19, AC-20, EC-8, EC-9): both formats parsed with RDF4J. */
class DcatViewTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final ValueFactory RDF = SimpleValueFactory.getInstance();
  private static final OperatorSettings OPERATOR =
      OperatorSettings.of(
          "Example Lab <b>",
          "https://lab.example/",
          "contact@lab.example",
          "https://lab.example/legal",
          "https://lab.example/privacy");

  @SuppressWarnings("ArrayRecordComponent") // never compared or changed
  private record Answer(int status, String contentType, @Nullable String vary, byte[] body) {}

  private static Answer get(DcatView view, @Nullable String accept) throws Exception {
    Javalin app =
        CatalogueServer.create(
                "127.0.0.1", 0, TestHealth.alwaysReady(), OpenApiDocument.load(), view::register)
            .start();
    try {
      HttpRequest.Builder request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/dcat"))
              .timeout(Duration.ofSeconds(10))
              .GET();
      if (accept != null) {
        request.header("Accept", accept);
      }
      HttpResponse<byte[]> response =
          CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
      assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
      return new Answer(
          response.statusCode(),
          response.headers().firstValue("Content-Type").orElse(""),
          response.headers().firstValue("Vary").orElse(null),
          response.body());
    } finally {
      app.stop();
    }
  }

  private static Model parse(byte[] body, RDFFormat format, String base) throws Exception {
    return Rio.parse(new ByteArrayInputStream(body), base, format);
  }

  private static IRI iri(String value) {
    return RDF.createIRI(value);
  }

  private static Set<Value> objects(Model model, Resource subject, String predicate) {
    return model.filter(subject, iri(predicate), null).objects();
  }

  @Test
  void bothFormatsCarryTheSameTriplesWithAbsoluteUrls() throws Exception {
    DcatView view = new DcatView("https://ofc.example", OPERATOR);
    Answer jsonLd = get(view, null);
    assertThat(jsonLd.status()).isEqualTo(200);
    assertThat(jsonLd.contentType()).isEqualTo("application/ld+json");
    assertThat(jsonLd.vary()).isEqualTo("Accept");
    Answer turtle = get(view, "text/turtle");
    assertThat(turtle.contentType()).isEqualTo("text/turtle; charset=utf-8");
    String base = "https://elsewhere.example/dcat";
    Model a = parse(jsonLd.body(), RDFFormat.JSONLD, base);
    Model b = parse(turtle.body(), RDFFormat.TURTLE, base);
    assertThat(Models.isomorphic(a, b)).isTrue();
    assertThat(a).hasSize(view.triples().size());

    IRI catalog = iri("https://ofc.example/dcat#catalog");
    IRI service = iri("https://ofc.example/dcat#api");
    assertThat(objects(a, catalog, DcatView.RDF + "type"))
        .containsExactly(iri(DcatView.DCAT + "Catalog"));
    assertThat(objects(a, catalog, DcatView.DCT + "title"))
        .containsExactly(RDF.createLiteral("OFF Catalogue", "en"));
    assertThat(objects(a, catalog, DcatView.FOAF + "homepage"))
        .containsExactly(iri("https://ofc.example/"));
    assertThat(objects(a, catalog, DcatView.DCT + "conformsTo"))
        .containsExactly(iri(DcatView.SPECIFICATION));
    assertThat(objects(a, catalog, DcatView.DCAT + "service")).containsExactly(service);
    assertThat(a.filter(null, iri(DcatView.DCAT + "dataset"), null)).isEmpty();
    assertThat(objects(a, service, DcatView.RDF + "type"))
        .containsExactly(iri(DcatView.DCAT + "DataService"));
    assertThat(objects(a, service, DcatView.DCAT + "endpointURL"))
        .containsExactly(iri("https://ofc.example/"));
    assertThat(objects(a, service, DcatView.DCAT + "endpointDescription"))
        .containsExactly(iri("https://ofc.example/openapi.json"));

    // AC-20: publisher and contact point
    Resource publisher =
        (Resource) objects(a, catalog, DcatView.DCT + "publisher").iterator().next();
    assertThat(objects(a, publisher, DcatView.FOAF + "name"))
        .containsExactly(RDF.createLiteral("Example Lab <b>"));
    assertThat(objects(a, publisher, DcatView.FOAF + "homepage"))
        .containsExactly(iri("https://lab.example/"));
    Resource contact =
        (Resource) objects(a, catalog, DcatView.DCAT + "contactPoint").iterator().next();
    assertThat(objects(a, contact, DcatView.RDF + "type"))
        .containsExactly(iri(DcatView.VCARD + "Organization"));
    assertThat(objects(a, contact, DcatView.VCARD + "hasEmail"))
        .containsExactly(iri("mailto:contact@lab.example"));
    assertThat(objects(a, contact, DcatView.VCARD + "hasURL"))
        .containsExactly(iri("https://lab.example/"));
    assertThat(objects(a, contact, DcatView.VCARD + "fn"))
        .containsExactly(RDF.createLiteral("Example Lab <b>"));
    // legal notice and privacy are page footer details only
    String text = new String(jsonLd.body(), StandardCharsets.UTF_8);
    assertThat(text).doesNotContain("legal", "privacy");
  }

  @Test
  void withoutABaseUrlTheUrlsAreRelativeToTheDocument() throws Exception {
    DcatView view = new DcatView(null, OperatorSettings.none());
    String base = "https://host.example/dcat";
    Model a = parse(get(view, null).body(), RDFFormat.JSONLD, base);
    Model b = parse(get(view, "text/turtle").body(), RDFFormat.TURTLE, base);
    assertThat(Models.isomorphic(a, b)).isTrue();
    IRI catalog = iri("https://host.example/dcat#catalog");
    IRI service = iri("https://host.example/dcat#api");
    assertThat(objects(a, catalog, DcatView.FOAF + "homepage"))
        .containsExactly(iri("https://host.example/"));
    assertThat(objects(a, service, DcatView.DCAT + "endpointDescription"))
        .containsExactly(iri("https://host.example/openapi.json"));
    // EC-9: no publisher and no contact point
    assertThat(a.filter(null, iri(DcatView.DCT + "publisher"), null)).isEmpty();
    assertThat(a.filter(null, iri(DcatView.DCAT + "contactPoint"), null)).isEmpty();
    Set<String> subjects =
        a.subjects().stream().map(Value::stringValue).collect(Collectors.toSet());
    assertThat(subjects).containsExactlyInAnyOrder(catalog.stringValue(), service.stringValue());
  }

  @Test
  void onlyAnEmailGivesAContactPointWithoutPublisher() throws Exception {
    DcatView view = new DcatView(null, OperatorSettings.of(null, null, "a@b.example", null, null));
    Model a = parse(get(view, null).body(), RDFFormat.JSONLD, "https://h.example/dcat");
    assertThat(a.filter(null, iri(DcatView.DCT + "publisher"), null)).isEmpty();
    assertThat(a.filter(null, iri(DcatView.VCARD + "hasEmail"), null).objects())
        .containsExactly(iri("mailto:a@b.example"));
  }

  @Test
  void acceptDecidesTheFormat() throws Exception {
    DcatView view = new DcatView(null, OperatorSettings.none());
    assertThat(get(view, "text/html").contentType()).isEqualTo("application/ld+json");
    assertThat(get(view, "*/*").contentType()).isEqualTo("application/ld+json");
    assertThat(get(view, "text/turtle;q=0.9, application/ld+json").contentType())
        .isEqualTo("application/ld+json");
    assertThat(get(view, "application/ld+json;q=0.5, text/turtle").contentType())
        .startsWith("text/turtle");
  }

  @Test
  void prefersTurtleWeighsQualities() {
    assertThat(DcatView.prefersTurtle(null)).isFalse();
    assertThat(DcatView.prefersTurtle(" ")).isFalse();
    assertThat(DcatView.prefersTurtle("text/turtle")).isTrue();
    assertThat(DcatView.prefersTurtle("TEXT/TURTLE; charset=utf-8")).isTrue();
    assertThat(DcatView.prefersTurtle("text/turtle;q=0")).isFalse();
    assertThat(DcatView.prefersTurtle("text/turtle;q=x")).isFalse();
    assertThat(DcatView.prefersTurtle("text/turtle, */*")).isFalse();
    assertThat(DcatView.prefersTurtle("text/turtle, */*;q=0.1")).isTrue();
    assertThat(DcatView.prefersTurtle("text/turtle;q=0.8, application/*;q=0.9")).isFalse();
    assertThat(DcatView.prefersTurtle("text/html, text/turtle;q=0.2")).isTrue();
    assertThat(DcatView.prefersTurtle("application/json")).isFalse();
  }
}
