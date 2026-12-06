package org.openfitnessframework.off.catalogue.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The hand-written OpenAPI 3.1 document ({@code openapi/openapi.yaml}), converted once to the JSON
 * served at {@code /openapi.json}.
 */
public final class OpenApiDocument {

  /** Classpath resource of the document. */
  public static final String RESOURCE = "/openapi/openapi.yaml";

  private final byte[] json;

  private OpenApiDocument(byte[] json) {
    this.json = json;
  }

  /**
   * Loads the document from the classpath.
   *
   * @return the document
   * @throws UncheckedIOException if the resource is missing or not valid YAML
   */
  public static OpenApiDocument load() {
    try (InputStream in = OpenApiDocument.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IOException("missing resource " + RESOURCE);
      }
      JsonNode tree = YAMLMapper.builder().build().readTree(in);
      return new OpenApiDocument(JsonMapper.builder().build().writeValueAsBytes(tree));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Returns a copy of the document as JSON. */
  public byte[] json() {
    return json.clone();
  }
}
