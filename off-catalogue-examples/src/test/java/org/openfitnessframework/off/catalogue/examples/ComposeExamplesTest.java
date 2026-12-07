package org.openfitnessframework.off.catalogue.examples;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * PROJ-11 AC-4: the example environment names exactly the issuer hosts of the vendored examples, as
 * network aliases of the issuer host, as names of its TLS certificate and on the OFC's allowlist;
 * and the OFC trusts the environment's test CA and uses its test gateway.
 */
class ComposeExamplesTest {

  private static String compose() throws IOException {
    return Files.readString(
        Repository.root().resolve("deploy").resolve("compose.examples.yml"),
        StandardCharsets.UTF_8);
  }

  private static List<String> value(String text, String key) {
    Matcher matcher = Pattern.compile("(?m)^\\s+" + key + ":\\s*(\\S+)\\s*$").matcher(text);
    assertThat(matcher.find()).as(key).isTrue();
    return Pattern.compile(",").splitAsStream(matcher.group(1)).toList();
  }

  private static List<String> aliases(String text) {
    int start = text.indexOf("aliases:");
    assertThat(start).isPositive();
    List<String> aliases = new ArrayList<>();
    for (String line : text.substring(start).lines().toList()) {
      String trimmed = line.strip();
      if (trimmed.startsWith("- ")) {
        aliases.add(trimmed.substring(2).strip());
      } else if (!trimmed.isEmpty() && !trimmed.startsWith("aliases:")) {
        break;
      }
    }
    return aliases;
  }

  @Test
  void issuerHostsEqualTheHostsOfTheExamples() throws IOException {
    String text = compose();
    TreeSet<String> hosts = new TreeSet<>(Examples.read(Repository.examples()).issuerHosts());
    assertThat(new TreeSet<>(aliases(text))).isEqualTo(hosts);
    assertThat(new TreeSet<>(value(text, "TEST_TLS_HOSTS"))).isEqualTo(hosts);
    TreeSet<String> allowed = new TreeSet<>(value(text, "OFC_FETCH_ALLOWED_HOSTS"));
    assertThat(allowed.remove("gateway")).isTrue();
    assertThat(allowed).isEqualTo(hosts);
  }

  @Test
  void theOfcUsesTheTestCaAndTheTestGateway() throws IOException {
    String text = compose();
    assertThat(value(text, "OFC_FETCH_CA_FILE")).containsExactly("/run/test-tls/ca.pem");
    assertThat(value(text, "OFC_GATEWAY_JWKS_URL"))
        .containsExactly("http://gateway:8099/jwks.json");
    assertThat(value(text, "OFC_GATEWAY_ISSUER")).isEqualTo(value(text, "GATEWAY_ISSUER"));
    assertThat(value(text, "OFC_GATEWAY_AUDIENCE")).isEqualTo(value(text, "GATEWAY_AUDIENCE"));
    assertThat(text).contains("${OFC_EXAMPLES_PORT:-8080}:8080").contains("image: ${IMAGE");
  }
}
