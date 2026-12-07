package org.openfitnessframework.off.catalogue.server.dcat;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.server.pages.OperatorSettings;
import org.openfitnessframework.off.catalogue.server.pages.PageRoutes;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /dcat} (PROJ-15 AC-19, AC-20): a DCAT 3 description of the catalogue as one {@code
 * dcat:Catalog} with one {@code dcat:DataService} (the API), never a dataset per artifact. The
 * description is built once as a list of triples and written as JSON-LD (default) or Turtle (when
 * {@code Accept} prefers {@code text/turtle}), so that both carry the same triples.
 */
public final class DcatView {

  /** Media type of the JSON-LD answer. */
  public static final String JSON_LD = "application/ld+json";

  /** Media type of the Turtle answer. */
  public static final String TURTLE = "text/turtle";

  /** The specification the catalogue conforms to: OFF 0.3. */
  public static final String SPECIFICATION = "https://www.open-fitness-framework.org/spec/0.3/";

  static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
  static final String DCAT = "http://www.w3.org/ns/dcat#";
  static final String DCT = "http://purl.org/dc/terms/";
  static final String FOAF = "http://xmlns.com/foaf/0.1/";
  static final String VCARD = "http://www.w3.org/2006/vcard/ns#";

  /** The prefixes of both formats, in order. */
  private static final Map<String, String> PREFIXES = new LinkedHashMap<>();

  static {
    PREFIXES.put("dcat", DCAT);
    PREFIXES.put("dct", DCT);
    PREFIXES.put("foaf", FOAF);
    PREFIXES.put("vcard", VCARD);
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * An RDF term: an IRI (absolute or relative to the document) or a literal.
   *
   * @param value the IRI or the lexical form
   * @param iri whether it is an IRI
   * @param language the language tag of a literal, or null
   */
  record Term(String value, boolean iri, @Nullable String language) {
    static Term iri(String value) {
      return new Term(value, true, null);
    }

    static Term text(String value) {
      return new Term(value, false, null);
    }

    static Term english(String value) {
      return new Term(value, false, "en");
    }
  }

  /**
   * One statement.
   *
   * @param subject the subject IRI
   * @param predicate the predicate IRI (absolute)
   * @param object the object
   */
  record Triple(String subject, String predicate, Term object) {}

  private final List<Triple> triples;
  private final byte[] jsonLd;
  private final byte[] turtle;

  /**
   * Builds the description.
   *
   * @param baseUrl the public base URL without trailing slash, or null for URLs relative to {@code
   *     /dcat}
   * @param operator the operator details
   */
  public DcatView(@Nullable String baseUrl, OperatorSettings operator) {
    Objects.requireNonNull(operator, "operator");
    this.triples = triples(baseUrl, operator);
    this.jsonLd = jsonLd(triples).getBytes(StandardCharsets.UTF_8);
    this.turtle = turtle(triples).getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Registers {@code GET /dcat}.
   *
   * @param routes the server's routes
   */
  public void register(RoutesConfig routes) {
    routes.get("/dcat", this::answer);
  }

  private void answer(Context ctx) {
    boolean asTurtle = prefersTurtle(ctx.header("Accept"));
    ctx.header("Vary", "Accept");
    PageRoutes.securityHeaders(ctx);
    ctx.status(200);
    if (asTurtle) {
      ctx.contentType(TURTLE + "; charset=utf-8").result(turtle.clone());
    } else {
      ctx.contentType(JSON_LD).result(jsonLd.clone());
    }
  }

  /** The triples, in a stable order. */
  List<Triple> triples() {
    return triples;
  }

  /**
   * Whether an {@code Accept} header prefers Turtle over JSON-LD: {@code text/turtle} has a quality
   * above zero and above every range that covers JSON-LD ({@code application/ld+json}, {@code
   * application/json}, {@code application/*}, {@code *}{@code /*}). Ties go to JSON-LD.
   *
   * @param accept the header, or null
   * @return true for Turtle
   */
  static boolean prefersTurtle(@Nullable String accept) {
    if (accept == null || accept.isBlank()) {
      return false;
    }
    double turtle = 0;
    double jsonLd = 0;
    for (String part : accept.split(",", -1)) {
      String[] fields = part.split(";", -1);
      String range = fields[0].strip().toLowerCase(Locale.ROOT);
      double q = 1;
      for (int i = 1; i < fields.length; i++) {
        String parameter = fields[i].strip();
        if (parameter.toLowerCase(Locale.ROOT).startsWith("q=")) {
          try {
            q = Double.parseDouble(parameter.substring(2).strip());
          } catch (NumberFormatException e) {
            q = 0;
          }
        }
      }
      switch (range) {
        case TURTLE -> turtle = Math.max(turtle, q);
        case JSON_LD, "application/json", "application/*", "*/*" -> jsonLd = Math.max(jsonLd, q);
        default -> {
          // another type: neither
        }
      }
    }
    return turtle > 0 && turtle > jsonLd;
  }

  private static String url(@Nullable String baseUrl, String path, String relative) {
    return baseUrl == null ? relative : baseUrl + path;
  }

  private static List<Triple> triples(@Nullable String baseUrl, OperatorSettings operator) {
    String catalog = url(baseUrl, "/dcat#catalog", "#catalog");
    String service = url(baseUrl, "/dcat#api", "#api");
    String publisher = url(baseUrl, "/dcat#publisher", "#publisher");
    String contact = url(baseUrl, "/dcat#contact", "#contact");
    List<Triple> list = new ArrayList<>();
    list.add(new Triple(catalog, RDF + "type", Term.iri(DCAT + "Catalog")));
    list.add(new Triple(catalog, DCT + "title", Term.english("OFF Catalogue")));
    list.add(
        new Triple(
            catalog,
            DCT + "description",
            Term.english(
                "Repository and discovery service of the Open Fitness Framework: fitness"
                    + " profiles, assertion definitions, signed reports and the artifacts they"
                    + " pin, stored exactly as published and found through the API. The"
                    + " catalogue makes no claims about validity, trust or fitness.")));
    list.add(new Triple(catalog, FOAF + "homepage", Term.iri(url(baseUrl, "/", "./"))));
    list.add(new Triple(catalog, DCT + "conformsTo", Term.iri(SPECIFICATION)));
    list.add(new Triple(catalog, DCAT + "service", Term.iri(service)));
    String name = operator.name();
    String operatorUrl = operator.url();
    String mailto = operator.mailto();
    if (name != null || operatorUrl != null) {
      list.add(new Triple(catalog, DCT + "publisher", Term.iri(publisher)));
      list.add(new Triple(publisher, RDF + "type", Term.iri(FOAF + "Agent")));
      if (name != null) {
        list.add(new Triple(publisher, FOAF + "name", Term.text(name)));
      }
      if (operatorUrl != null) {
        list.add(new Triple(publisher, FOAF + "homepage", Term.iri(operatorUrl)));
      }
    }
    if (name != null || operatorUrl != null || mailto != null) {
      list.add(new Triple(catalog, DCAT + "contactPoint", Term.iri(contact)));
      list.add(new Triple(contact, RDF + "type", Term.iri(VCARD + "Organization")));
      if (name != null) {
        list.add(new Triple(contact, VCARD + "fn", Term.text(name)));
      }
      if (operatorUrl != null) {
        list.add(new Triple(contact, VCARD + "hasURL", Term.iri(operatorUrl)));
      }
      if (mailto != null) {
        list.add(new Triple(contact, VCARD + "hasEmail", Term.iri(mailto)));
      }
    }
    list.add(new Triple(service, RDF + "type", Term.iri(DCAT + "DataService")));
    list.add(new Triple(service, DCT + "title", Term.english("OFF Catalogue API")));
    list.add(new Triple(service, DCAT + "endpointURL", Term.iri(url(baseUrl, "/", "./"))));
    list.add(
        new Triple(
            service,
            DCAT + "endpointDescription",
            Term.iri(url(baseUrl, "/openapi.json", "openapi.json"))));
    list.add(new Triple(service, DCT + "conformsTo", Term.iri(SPECIFICATION)));
    return List.copyOf(list);
  }

  /** A predicate or type IRI as a compact IRI of the prefixes. */
  private static String compact(String iri) {
    for (Map.Entry<String, String> prefix : PREFIXES.entrySet()) {
      if (iri.startsWith(prefix.getValue())) {
        return prefix.getKey() + ":" + iri.substring(prefix.getValue().length());
      }
    }
    return iri;
  }

  private static String jsonLd(List<Triple> triples) {
    ObjectNode root = JSON.createObjectNode();
    ObjectNode context = root.putObject("@context");
    PREFIXES.forEach(context::put);
    ArrayNode graph = root.putArray("@graph");
    Map<String, ObjectNode> nodes = new LinkedHashMap<>();
    for (Triple triple : triples) {
      ObjectNode node =
          nodes.computeIfAbsent(
              triple.subject(),
              subject -> {
                ObjectNode created = graph.addObject();
                created.put("@id", subject);
                return created;
              });
      Term object = triple.object();
      if (triple.predicate().equals(RDF + "type")) {
        add(node, "@type", JSON.getNodeFactory().stringNode(compact(object.value())));
        continue;
      }
      ObjectNode value = JSON.createObjectNode();
      if (object.iri()) {
        value.put("@id", object.value());
      } else {
        value.put("@value", object.value());
        String language = object.language();
        if (language != null) {
          value.put("@language", language);
        }
      }
      add(node, compact(triple.predicate()), value);
    }
    return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
  }

  /** Sets a member, turning it into an array when it is given again. */
  private static void add(ObjectNode node, String name, tools.jackson.databind.JsonNode value) {
    tools.jackson.databind.JsonNode existing = node.get(name);
    if (existing == null) {
      node.set(name, value);
    } else if (existing instanceof ArrayNode array) {
      array.add(value);
    } else {
      ArrayNode array = node.putArray(name);
      array.add(existing);
      array.add(value);
    }
  }

  private static String turtle(List<Triple> triples) {
    StringBuilder out = new StringBuilder();
    PREFIXES.forEach((prefix, iri) ->
        out.append("@prefix ").append(prefix).append(": <").append(iri).append("> .\n"));
    String subject = null;
    for (Triple triple : triples) {
      if (!triple.subject().equals(subject)) {
        if (subject != null) {
          out.append(" .\n");
        }
        out.append('\n').append('<').append(triple.subject()).append(">\n    ");
        subject = triple.subject();
      } else {
        out.append(" ;\n    ");
      }
      String predicate =
          triple.predicate().equals(RDF + "type") ? "a" : compact(triple.predicate());
      out.append(predicate).append(' ');
      Term object = triple.object();
      if (object.iri()) {
        String compact = triple.predicate().equals(RDF + "type") ? compact(object.value()) : null;
        if (compact != null && !compact.equals(object.value())) {
          out.append(compact);
        } else {
          out.append('<').append(object.value()).append('>');
        }
      } else {
        out.append('"').append(escape(object.value())).append('"');
        String language = object.language();
        if (language != null) {
          out.append('@').append(language);
        }
      }
    }
    if (subject != null) {
      out.append(" .\n");
    }
    return out.toString();
  }

  /** A Turtle string literal body (ECHAR and UCHAR escapes). */
  static String escape(String value) {
    StringBuilder out = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x7f) {
            out.append(String.format(Locale.ROOT, "\\u%04X", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }
}
