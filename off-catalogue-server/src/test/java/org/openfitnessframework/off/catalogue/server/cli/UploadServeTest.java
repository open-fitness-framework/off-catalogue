package org.openfitnessframework.off.catalogue.server.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.catalogue.server.upload.UploadSettings;
import org.openfitnessframework.off.catalogue.store.ArtifactType;
import picocli.CommandLine;

/** PROJ-16 AC-9 to AC-11, AC-13, AC-14 and EC-11: the upload settings of {@code ofc serve}. */
class UploadServeTest {

  @TempDir Path tmp;

  private ServeCommand serve(String... args) {
    List<String> all =
        new ArrayList<>(
            List.of(
                "--port",
                "0",
                "--host",
                "127.0.0.1",
                "--database-url",
                "jdbc:postgresql://127.0.0.1:1/ofc",
                "--blob-store",
                "file",
                "--blob-dir",
                tmp.resolve("blobs").toString()));
    all.addAll(List.of(args));
    ServeCommand serve = new ServeCommand();
    new CommandLine(serve).parseArgs(all.toArray(String[]::new));
    return serve;
  }

  private static void assertUsageError(ServeCommand serve, String... messages) {
    assertThatThrownBy(serve::start)
        .isInstanceOf(CommandLine.ParameterException.class)
        .hasMessageContainingAll(messages);
  }

  @Test
  void theDefaultsAreTheDocumentedOnes() {
    ServeCommand serve = serve();
    UploadSettings settings = serve.upload.settings(serve.spec);
    assertThat(settings).isEqualTo(UploadSettings.defaults());
    assertThat(settings.maxBytes(ArtifactType.EVIDENCE)).isEqualTo(16L << 20);
    assertThat(settings.maxBytes(ArtifactType.SCHEMA_BUNDLE)).isEqualTo(64L << 20);
    assertThat(settings.maxBytes(ArtifactType.CODELIST)).isEqualTo(16L << 20);
    assertThat(settings.maxBytes(ArtifactType.METHOD)).isEqualTo(4L << 20);
    assertThat(settings.maxBytes(ArtifactType.SCHEMA)).isEqualTo(4L << 20);
    assertThat(settings.maxBytes(ArtifactType.CONFIGURATION)).isEqualTo(1L << 20);
    assertThat(settings.concurrency()).isEqualTo(4);
    assertThat(settings.largestLimit() * settings.concurrency()).isEqualTo(256L << 20);
  }

  @Test
  void readsEverySetting() {
    ServeCommand serve =
        serve(
            "--upload-max-bytes-schema-bundle",
            "100",
            "--upload-media-types-evidence",
            " Text/Plain , application/pdf ",
            "--upload-concurrency",
            "2");
    UploadSettings settings = serve.upload.settings(serve.spec);
    assertThat(settings.maxBytes(ArtifactType.SCHEMA_BUNDLE)).isEqualTo(100);
    assertThat(settings.mediaTypes().get(ArtifactType.EVIDENCE))
        .containsExactlyInAnyOrder("text/plain", "application/pdf");
    assertThat(settings.concurrency()).isEqualTo(2);
  }

  @Test
  void invalidSizeLimitsAreUsageErrors() {
    for (String type :
        List.of("evidence", "schema-bundle", "codelist", "method", "schema", "configuration")) {
      String variable =
          "OFC_UPLOAD_MAX_BYTES_" + type.toUpperCase(java.util.Locale.ROOT).replace('-', '_');
      for (String value : List.of("0", "-1", "1.5", "16MiB", "", "99999999999999999999")) {
        assertUsageError(serve("--upload-max-bytes-" + type, value), variable);
      }
    }
  }

  @Test
  void invalidAllowlistsAreUsageErrors() {
    for (String type :
        List.of("evidence", "schema-bundle", "codelist", "method", "schema", "configuration")) {
      String variable =
          "OFC_UPLOAD_MEDIA_TYPES_" + type.toUpperCase(java.util.Locale.ROOT).replace('-', '_');
      for (String value :
          List.of(
              "",
              " , ",
              "json",
              "text/plain; charset=utf-8",
              "application/json,text/html",
              "IMAGE/SVG+XML",
              "application/javascript",
              "application/ecmascript",
              "text/javascript",
              "application/xhtml+xml")) {
        assertUsageError(serve("--upload-media-types-" + type, value), variable);
      }
    }
  }

  @Test
  void anInvalidConcurrencyIsAUsageError() {
    for (String value : List.of("0", "-2", "x", "2000")) {
      assertUsageError(serve("--upload-concurrency", value), "OFC_UPLOAD_CONCURRENCY");
    }
  }

  @Test
  void ofcServeExitsWithCode2AndNamesTheSetting() {
    StringWriter err = new StringWriter();
    int code =
        Ofc.commandLine(new PrintWriter(new StringWriter(), true), new PrintWriter(err, true))
            .execute(
                "serve",
                "--blob-store",
                "file",
                "--blob-dir",
                tmp.resolve("blobs").toString(),
                "--database-url",
                "jdbc:postgresql://127.0.0.1:1/ofc",
                "--upload-media-types-configuration",
                "text/html");
    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).contains("OFC_UPLOAD_MEDIA_TYPES_CONFIGURATION");
  }
}
