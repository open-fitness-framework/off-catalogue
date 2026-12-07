package org.openfitnessframework.off.catalogue.server.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * PROJ-13 AC-9: every event that the code logs is listed in the event catalogue of {@code
 * docs/operations.md}, and every listed event is logged. Event names are string literals in {@code
 * setMessage(…)}; the old text format ({@code LOG.info("event key={}")}) is not allowed.
 */
public class EventCatalogueTest {

  private static final Path ROOT =
      java.util.Objects.requireNonNull(Path.of("").toAbsolutePath().getParent(), "module root");

  private static final List<Path> SOURCES =
      List.of(
          ROOT.resolve("off-catalogue-core/src/main/java"),
          ROOT.resolve("off-catalogue-server/src/main/java"));

  private static final Path CATALOGUE = ROOT.resolve("docs/operations.md");

  private static final Pattern SET_MESSAGE = Pattern.compile("\\.setMessage\\(");

  private static final Pattern LITERAL = Pattern.compile("\"([^\"\\\\]*)\"");

  private static final Pattern EVENT = Pattern.compile("[a-z][a-z_]*(\\.[a-z][a-z_]*)+");

  private static final Pattern TEXT_LOG =
      Pattern.compile("\\bLOG\\s*\\.\\s*(trace|debug|info|warn|error)\\s*\\(");

  private static final Pattern ROW = Pattern.compile("^\\| `([a-z_.]+)` \\|", Pattern.MULTILINE);

  /** Events written by the encoder itself rather than a {@code setMessage} call. */
  private static final Set<String> ENCODER_EVENTS = Set.of(JsonLineEncoder.LIBRARY_EVENT);

  /**
   * The events of the catalogue.
   *
   * @return event names
   * @throws IOException if the document cannot be read
   */
  public static Set<String> catalogue() throws IOException {
    String document = Files.readString(CATALOGUE, StandardCharsets.UTF_8);
    int start = document.indexOf("**Event catalogue.**");
    assertThat(start).as("event catalogue in docs/operations.md").isNotNegative();
    int end = document.indexOf("\n## ", start);
    Matcher rows = ROW.matcher(document.substring(start, end < 0 ? document.length() : end));
    Set<String> events = new TreeSet<>();
    while (rows.find()) {
      events.add(rows.group(1));
    }
    return events;
  }

  /** Event name → the files that log it. */
  private static Map<String, List<String>> logged() throws IOException {
    Map<String, List<String>> events = new TreeMap<>();
    for (Path root : SOURCES) {
      try (Stream<Path> files = Files.walk(root)) {
        for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
          String source = Files.readString(file, StandardCharsets.UTF_8);
          String name = root.relativize(file).toString();
          assertThat(TEXT_LOG.matcher(source).find())
              .as("%s logs text instead of an event with fields", name)
              .isFalse();
          Matcher call = SET_MESSAGE.matcher(source);
          while (call.find()) {
            String argument = argument(source, call.end());
            Matcher literal = LITERAL.matcher(argument);
            List<String> found = new ArrayList<>();
            while (literal.find()) {
              found.add(literal.group(1));
            }
            assertThat(found)
                .as("%s: setMessage(%s) must name its event as a literal", name, argument)
                .isNotEmpty()
                .allMatch(e -> EVENT.matcher(e).matches());
            for (String event : found) {
              events.computeIfAbsent(event, unused -> new ArrayList<>()).add(name);
            }
          }
        }
      }
    }
    return events;
  }

  /** The text up to the closing parenthesis of a call. */
  private static String argument(String source, int from) {
    int depth = 1;
    boolean quoted = false;
    for (int i = from; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '"' && source.charAt(i - 1) != '\\') {
        quoted = !quoted;
      } else if (!quoted && c == '(') {
        depth++;
      } else if (!quoted && c == ')' && --depth == 0) {
        return source.substring(from, i);
      }
    }
    throw new AssertionError("unbalanced setMessage call");
  }

  @Test
  void everyLoggedEventIsInTheCatalogue() throws IOException {
    Map<String, List<String>> logged = logged();
    Set<String> catalogue = catalogue();

    assertThat(logged).isNotEmpty();
    assertThat(logged.keySet())
        .as("events missing from the catalogue in docs/operations.md")
        .allMatch(catalogue::contains, "listed in the catalogue");
  }

  @Test
  void everyCataloguedEventIsLogged() throws IOException {
    Set<String> logged = new TreeSet<>(logged().keySet());
    logged.addAll(ENCODER_EVENTS);

    assertThat(catalogue())
        .as("events in the catalogue that the code does not log")
        .isSubsetOf(logged);
  }

  @Test
  void theScanFindsTheEventsOfCoreAndServer() throws IOException {
    assertThat(logged())
        .containsKeys(
            "artifact.stored", "report.ingested", "http.request", "request.failed", "jwks.fetched")
        .containsKeys("definition.published", "profile.published");
  }
}
