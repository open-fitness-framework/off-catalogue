package org.openfitnessframework.off.catalogue.e2e.perf;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * AC-5: the small data set through the API into the empty database (definitions, profiles, reports
 * of the test issuer, then a tenth withdrawn through the API and five reports deleted with {@code
 * ofc artifact delete}), every table read; then the tables emptied, the same documents seeded and
 * the tables read again. The two must be equal apart from the times the OFC sets.
 */
final class RowCheck {

  private RowCheck() {}

  /** What was sent and what differs. */
  record Result(
      int definitions,
      int profiles,
      int reports,
      int withdrawn,
      int deleted,
      int tables,
      long rows,
      List<String> differences) {

    boolean equal() {
      return differences.isEmpty();
    }
  }

  static Result run(PerfEnvironment env, RunServers servers, Measurement http, Instant deadline)
      throws Exception {
    String issuer = servers.issuerUri();
    DataSet small = new DataSet(PerfConfig.small(), i -> issuer);
    TestReports.IssuerKey key = small.key(0);
    servers.serveIssuerJwks(TestReports.jwksOf(key));
    PerfConfig config = small.config();
    for (int d = 0; d < config.definitions(); d++) {
      expect(
          http,
          post(
              "/v1/definitions",
              small.definitionDocument(d).getBytes(StandardCharsets.UTF_8),
              "application/json",
              servers),
          201,
          "definition " + d);
    }
    for (int i = 0; i < config.profiles(); i++) {
      expect(
          http,
          post("/v1/profiles", small.profile(i).bytes(), "application/json", servers),
          201,
          "profile " + i);
    }
    String[] digests = new String[config.slots()];
    for (int j = 0; j < config.slots(); j++) {
      byte[] jws = small.jws(small.slot(j));
      digests[j] = Sha256.of(jws).hex();
      expect(http, post("/v1/reports", jws, "application/vc+jwt", servers), 201, "report " + j);
    }
    int withdrawn = 0;
    for (int j = 0; j < config.slots(); j++) {
      if (DataSet.isWithdrawn(j) && !small.isDeleted(j)) {
        withdraw(http, servers, digests[j]);
        withdrawn++;
      }
    }
    for (int i = 0; i < config.profiles(); i++) {
      DataSet.Profile p = small.profile(i);
      if (p.withdrawn()) {
        withdraw(http, servers, p.digest());
        withdrawn++;
      }
    }
    int deleted = 0;
    for (int j = 0; j < config.slots(); j++) {
      if (small.isDeleted(j)) {
        String reason = DataSet.REASONS.get((j / config.deleteEvery()) % DataSet.REASONS.size());
        PerfEnvironment.CommandResult result =
            env.ofc("artifact", "delete", "--digest", digests[j], "--reason", reason);
        if (result.exitCode() != 0) {
          throw new PerfFailure(
              "AC-5", "ofc artifact delete of report " + j + " failed: " + result.output());
        }
        deleted++;
      }
    }
    Database db = env.database();
    Map<String, List<String>> api = TableDump.read(db);
    new Seeder(db, small, 2).seed(deadline);
    Map<String, List<String>> seeded = TableDump.read(db);
    long rows = api.values().stream().mapToLong(List::size).sum();
    return new Result(
        config.definitions(),
        config.profiles(),
        config.slots(),
        withdrawn,
        deleted,
        api.size(),
        rows,
        TableDump.differences(api, seeded));
  }

  private static Shape.Request post(String path, byte[] body, String type, RunServers servers) {
    return Shape.Request.post(path, body, type, servers.publishToken());
  }

  private static void withdraw(Measurement http, RunServers servers, String hex) throws Exception {
    Measurement.Response response =
        http.send(
            new Shape.Request(
                "PUT",
                "/v1/artifacts/sha256/" + hex + "/withdrawal",
                null,
                null,
                "Bearer " + servers.publishToken()));
    if (response.status() / 100 != 2) {
      throw new PerfFailure(
          "AC-5",
          "withdrawing "
              + hex
              + " answered "
              + response.status()
              + ": "
              + new String(response.body(), StandardCharsets.UTF_8));
    }
  }

  private static void expect(Measurement http, Shape.Request request, int status, String what)
      throws Exception {
    Measurement.Response response = http.send(request);
    if (response.status() != status) {
      throw new PerfFailure(
          "AC-5",
          what
              + " answered "
              + response.status()
              + " instead of "
              + status
              + ": "
              + new String(response.body(), StandardCharsets.UTF_8));
    }
  }
}
