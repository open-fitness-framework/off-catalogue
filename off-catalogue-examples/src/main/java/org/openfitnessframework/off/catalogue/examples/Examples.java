package org.openfitnessframework.off.catalogue.examples;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The vendored specification examples ({@code vendor/off-specification/examples/}), read from their
 * files only: the artifact index ({@code artifacts.json}), the definitions and profiles it lists,
 * the reports with the TEST-ONLY key and {@code kid} of {@code src/manifest.json}, and the
 * documented requests. Nothing here is typed in; a changed example changes what is loaded and
 * checked.
 */
public final class Examples {

  /** An entry of an example's {@code artifacts.json}. */
  public record Artifact(String id, String digest, String path) {}

  /** A definition or profile file, its pinned digest and its exact bytes. */
  @SuppressWarnings("ArrayRecordComponent") // the bytes are never changed or compared
  public record Document(
      Example example, String id, String digest, String path, String type, byte[] bytes) {

    /** The repository-relative name used in messages, e.g. {@code appendix-a/profile.json}. */
    public String name() {
      return example.name() + "/" + path;
    }

    /** The parsed document. */
    public Map<String, Object> json() {
      return Json.object(Json.parse(bytes), name());
    }
  }

  /** A report: its credential, the key and {@code kid} it is signed with, and the pinned digest. */
  public record Report(
      Example example,
      String id,
      String digest,
      String path,
      String credentialPath,
      Map<String, Object> credential,
      BigInteger privateScalar,
      String kid) {

    /** The repository-relative name of the credential file, used in messages. */
    public String name() {
      return example.name() + "/" + credentialPath;
    }

    /** The credential {@code issuer}. */
    public String issuer() {
      return Json.string(credential, "issuer");
    }

    /** The JWS of the credential, signed now (deterministically, RFC 6979). */
    public byte[] sign() {
      return Es256.compactJws(privateScalar, kid, credential);
    }

    /** The public key coordinates as a public JWK with the report's {@code kid}. */
    public Map<String, Object> publicJwk() {
      BigInteger[] q = Es256.publicPoint(privateScalar);
      Map<String, Object> jwk = new LinkedHashMap<>();
      jwk.put("kty", "EC");
      jwk.put("crv", "P-256");
      jwk.put("kid", kid);
      jwk.put("use", "sig");
      jwk.put("alg", "ES256");
      jwk.put("x", Es256.b64(Es256.bytes(q[0])));
      jwk.put("y", Es256.b64(Es256.bytes(q[1])));
      return jwk;
    }
  }

  /** A documented request of an example. */
  public record Request(Example example, String path, Map<String, Object> json) {

    /** The repository-relative name, e.g. {@code inspire-road-network/requests/….json}. */
    public String name() {
      return example.name() + "/" + path;
    }
  }

  /** One example folder. */
  public record Example(String name, Path dir, List<Artifact> artifacts) {

    /** The artifact index entry with this digest, if any. */
    public Optional<Artifact> byDigest(String digest) {
      return artifacts.stream().filter(a -> a.digest().equals(digest)).findFirst();
    }
  }

  private final List<Example> examples;
  private final List<Document> definitions = new ArrayList<>();
  private final List<Document> profiles = new ArrayList<>();
  private final List<Report> reports = new ArrayList<>();
  private final List<Request> requests = new ArrayList<>();

  private Examples(Path root) throws IOException {
    List<Path> dirs;
    try (Stream<Path> list = Files.list(root)) {
      dirs = list.filter(p -> Files.isRegularFile(p.resolve("artifacts.json"))).sorted().toList();
    }
    if (dirs.isEmpty()) {
      throw new ExampleException("no examples (folders with artifacts.json) in " + root);
    }
    List<Example> found = new ArrayList<>();
    for (Path dir : dirs) {
      Example example = readExample(dir);
      found.add(example);
      readDocuments(example);
      readReports(example);
      readRequests(example);
    }
    examples = List.copyOf(found);
  }

  /** Reads the examples below {@code root}; fails naming the file of the first problem. */
  public static Examples read(Path root) {
    try {
      return new Examples(root);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public List<Example> examples() {
    return examples;
  }

  /** The assertion definitions, in example and path order. */
  public List<Document> definitions() {
    return List.copyOf(definitions);
  }

  /** The fitness profiles, in example and path order. */
  public List<Document> profiles() {
    return List.copyOf(profiles);
  }

  /** The reports, in example and manifest order. */
  public List<Report> reports() {
    return List.copyOf(reports);
  }

  /** The documented requests, in example and path order. */
  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /**
   * The issuers of the reports: issuer URI → their public JWKs (one per distinct {@code kid}),
   * sorted by issuer URI.
   */
  public Map<String, List<Map<String, Object>>> issuers() {
    Map<String, Map<String, Map<String, Object>>> keys = new TreeMap<>();
    for (Report report : reports) {
      keys.computeIfAbsent(report.issuer(), i -> new LinkedHashMap<>())
          .putIfAbsent(report.kid(), report.publicJwk());
    }
    Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
    keys.forEach((issuer, byKid) -> out.put(issuer, List.copyOf(byKid.values())));
    return out;
  }

  /** The host names of the issuer URIs, sorted. */
  public List<String> issuerHosts() {
    return issuers().keySet().stream()
        .map(issuer -> String.valueOf(URI.create(issuer).getHost()))
        .distinct()
        .sorted()
        .toList();
  }

  /** The lowercase hex SHA-256 of bytes. */
  public static String sha256(byte[] data) {
    return HexFormat.of().formatHex(Es256.sha256(data));
  }

  private static Example readExample(Path dir) throws IOException {
    String name = String.valueOf(dir.getFileName());
    Map<String, Object> index = parse(dir, "artifacts.json", name);
    List<Artifact> artifacts = new ArrayList<>();
    for (Object entry : Json.array(index, "artifacts")) {
      Map<String, Object> artifact = Json.object(entry, name + "/artifacts.json entry");
      Map<String, Object> digest = Json.object(artifact, "digest");
      if (!"sha-256".equals(Json.string(digest, "algorithm"))) {
        throw new ExampleException(name + "/artifacts.json: digest algorithm is not sha-256");
      }
      artifacts.add(
          new Artifact(
              Json.string(artifact, "id"),
              Json.string(digest, "value"),
              Json.string(artifact, "path")));
    }
    return new Example(name, dir, List.copyOf(artifacts));
  }

  private void readDocuments(Example example) throws IOException {
    List<Artifact> sorted = new ArrayList<>(example.artifacts());
    sorted.sort((a, b) -> a.path().compareTo(b.path()));
    for (Artifact artifact : sorted) {
      Path file = example.dir().resolve(artifact.path());
      if (artifact.path().endsWith(".jwt")) {
        continue; // signed reports are never stored; readReports signs their credentials
      }
      String name = example.name() + "/" + artifact.path();
      if (!Files.isRegularFile(file)) {
        throw new ExampleException(name + ": listed in artifacts.json but missing");
      }
      byte[] bytes = Files.readAllBytes(file);
      String actual = sha256(bytes);
      if (!actual.equals(artifact.digest())) {
        throw new ExampleException(
            name
                + ": SHA-256 "
                + actual
                + " differs from the digest "
                + artifact.digest()
                + " in artifacts.json");
      }
      Map<String, Object> json = Json.object(Json.parse(bytes), name);
      String type = Json.member(json, "type").map(String::valueOf).orElse("");
      Document document =
          new Document(example, artifact.id(), artifact.digest(), artifact.path(), type, bytes);
      if (type.equals("AssertionDefinition")) {
        definitions.add(document);
      } else if (type.equals("FitnessProfile")) {
        profiles.add(document);
      }
    }
  }

  private void readReports(Example example) throws IOException {
    Map<String, Object> manifest = parse(example.dir(), "src/manifest.json", example.name());
    Map<String, Object> keyFiles = Json.object(manifest, "keys");
    for (Object entry : Json.array(manifest, "artifacts")) {
      Map<String, Object> artifact = Json.object(entry, example.name() + "/src/manifest.json");
      Optional<Object> sign = Json.member(artifact, "sign");
      if (sign.isEmpty()) {
        continue;
      }
      Map<String, Object> signing = Json.object(sign.get(), "sign");
      String output = Json.string(artifact, "output");
      String credentialPath = Json.string(artifact, "credentialOutput");
      String keyName = Json.string(signing, "key");
      Object keyFile = keyFiles.getOrDefault(keyName, Json.NULL);
      if (!(keyFile instanceof String keyPath)) {
        throw new ExampleException(
            example.name() + "/src/manifest.json: no key file for " + keyName);
      }
      Artifact pinned =
          example.artifacts().stream()
              .filter(a -> a.path().equals(output))
              .findFirst()
              .orElseThrow(() ->
                  new ExampleException(example.name() + "/artifacts.json: no entry for " + output));
      Map<String, Object> jwk = parse(example.dir(), "src/" + keyPath, example.name());
      if (!"EC".equals(Json.string(jwk, "kty")) || !"P-256".equals(Json.string(jwk, "crv"))) {
        throw new ExampleException(example.name() + "/src/" + keyPath + ": not a P-256 key");
      }
      BigInteger d = Es256.unsigned(Json.string(jwk, "d"));
      BigInteger[] q = Es256.publicPoint(d);
      if (!q[0].equals(Es256.unsigned(Json.string(jwk, "x")))
          || !q[1].equals(Es256.unsigned(Json.string(jwk, "y")))) {
        throw new ExampleException(
            example.name() + "/src/" + keyPath + ": x and y do not belong to d");
      }
      Map<String, Object> credential = parse(example.dir(), credentialPath, example.name());
      reports.add(
          new Report(
              example,
              pinned.id(),
              pinned.digest(),
              output,
              credentialPath,
              credential,
              d,
              Json.string(signing, "kid")));
    }
  }

  private void readRequests(Example example) throws IOException {
    List<String> paths = new ArrayList<>();
    if (Files.isRegularFile(example.dir().resolve("request.json"))) {
      paths.add("request.json");
    }
    Path dir = example.dir().resolve("requests");
    if (Files.isDirectory(dir)) {
      try (Stream<Path> list = Files.list(dir)) {
        list.map(p -> "requests/" + p.getFileName())
            .filter(p -> p.endsWith(".json"))
            .sorted()
            .forEach(paths::add);
      }
    }
    for (String path : paths) {
      requests.add(new Request(example, path, parse(example.dir(), path, example.name())));
    }
  }

  private static Map<String, Object> parse(Path dir, String path, String example)
      throws IOException {
    Path file = dir.resolve(path);
    String name = example + "/" + dir.relativize(file);
    if (!Files.isRegularFile(file)) {
      throw new ExampleException(name + ": missing");
    }
    try {
      return Json.object(Json.parse(Files.readAllBytes(file)), name);
    } catch (Json.JsonException e) {
      throw new ExampleException(name + ": " + e.getMessage());
    }
  }

  /** A problem with the vendored examples, naming the file. */
  public static final class ExampleException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public ExampleException(String message) {
      super(message);
    }
  }
}
