package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * PROJ-11 AC-3: the vendored {@code TEST-ONLY-*.private.jwk.json} files are the only private keys
 * in the repository, and no JWS is committed. Checks the working tree (build output, Git data and
 * dependencies excluded). The patterns are assembled at run time, so this file matches none.
 */
class RepositoryKeysTest {

  private static final Set<String> SKIPPED = Set.of(".git", "target", "node_modules", ".idea");

  private static final Pattern TEST_ONLY_KEY =
      Pattern.compile(
          "vendor/off-specification/examples/[^/]+/src/keys/TEST-ONLY-[^/]+\\.private\\.jwk\\.json");

  /** A JSON member {@code "d"} next to {@code "kty"}: a private JWK. */
  private static final Pattern PRIVATE_JWK =
      Pattern.compile("\"" + "d" + "\"\\s*:\\s*\"[A-Za-z0-9_-]{20,}\"");

  private static final Pattern PEM_PRIVATE_KEY =
      Pattern.compile(
          "-----" + "BEGIN [A-Z ]*" + "PRIVATE" + " KEY-----\\s+[A-Za-z0-9+/=\\s]{40,}-----END");

  /** A compact JWS: base64url of a JSON header ("{\"" starts as eyJ), payload and signature. */
  private static final Pattern COMPACT_JWS =
      Pattern.compile("e" + "yJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{20,}");

  private static List<Path> files() throws IOException {
    Path root = Repository.root();
    List<Path> files = new ArrayList<>();
    try (Stream<Path> walk = Files.walk(root)) {
      walk.filter(Files::isRegularFile)
          .filter(p -> {
            for (Path part : root.relativize(p)) {
              if (SKIPPED.contains(part.toString())) {
                return false;
              }
            }
            return true;
          })
          .forEach(files::add);
    }
    return files;
  }

  private static String name(Path file) {
    return Repository.root().relativize(file).toString().replace('\\', '/');
  }

  @Test
  void theTestOnlyKeysAreTheOnlyPrivateKeysAndNoJwsIsCommitted() throws IOException {
    List<String> privateKeys = new ArrayList<>();
    List<String> jws = new ArrayList<>();
    for (Path file : files()) {
      String name = name(file);
      if (name.endsWith(".jwt") || name.endsWith(".jws")) {
        jws.add(name);
        continue;
      }
      String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
      if (PRIVATE_JWK.matcher(text).find() || PEM_PRIVATE_KEY.matcher(text).find()) {
        privateKeys.add(name);
      }
      if (COMPACT_JWS.matcher(text).find()) {
        jws.add(name);
      }
    }
    assertThat(jws).isEmpty();
    assertThat(privateKeys).isNotEmpty().allMatch(n -> TEST_ONLY_KEY.matcher(n).matches());
  }

  @Test
  void thePatternsFindWhatTheyLookFor() {
    String header = Es256.b64("{\"alg\":\"ES256\",\"kid\":\"k\"}".getBytes(StandardCharsets.UTF_8));
    String payload = Es256.b64("{\"iss\":\"https://x.example/\"}".getBytes(StandardCharsets.UTF_8));
    String token = header + "." + payload + "." + "A".repeat(40);
    assertThat(COMPACT_JWS.matcher(token).find()).isTrue();
    assertThat(PRIVATE_JWK.matcher("{\"kty\":\"EC\",\"d\":\"" + "x".repeat(43) + "\"}").find())
        .isTrue();
    String pem =
        "-----"
            + "BEGIN "
            + "PRIVATE KEY-----\n"
            + "A".repeat(64)
            + "\n-----"
            + "END PRIVATE KEY-----";
    assertThat(PEM_PRIVATE_KEY.matcher(pem).find()).isTrue();
  }
}
