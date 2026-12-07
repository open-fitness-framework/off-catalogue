package org.openfitnessframework.off.catalogue.e2e.perf;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.ingest.TestReports;

/**
 * The request shapes of AC-9 to AC-12 and AC-14, with values drawn from the data set. Searches draw
 * a stored, not withdrawn report and use its subject, so that the drawn values exist (EC-5);
 * requirements searches pair a snapshot with an active profile of the snapshot's theme.
 */
final class Shapes {

  static final int SNAPSHOT_BUDGET_MS = 50;
  static final int REQUIREMENTS_BUDGET_MS = 200;
  static final int PINNED_BUDGET_MS = 20;
  static final int INGEST_BUDGET_MS = 200;

  /** What the shapes draw from. */
  record Context(
      DataSet data,
      Seeder seeded,
      String testIssuer,
      TestReports.IssuerKey testKey,
      Supplier<String> publishToken,
      List<String> cursors,
      AtomicInteger ingested) {}

  private final Context ctx;
  private final DataSet data;
  private final PerfConfig config;

  private Shapes(Context ctx) {
    this.ctx = Objects.requireNonNull(ctx, "ctx");
    this.data = ctx.data();
    this.config = data.config();
  }

  static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /** A stored report (deleted ones excluded); withdrawn ones only if {@code withdrawn}. */
  private DataSet.Slot report(SplittableRandom random, boolean withdrawn) {
    while (true) {
      int j = random.nextInt(config.slots());
      if (data.isDeleted(j) || (!withdrawn && DataSet.isWithdrawn(j))) {
        continue;
      }
      return data.slot(j);
    }
  }

  private DataSet.Subject big() {
    return data.subject(config.bigSnapshot());
  }

  private static String include(boolean include) {
    return include ? "&withdrawn=include" : "";
  }

  // --- the shapes of one criterion ---

  private void snapshotBinding(
      List<Shape> shapes, boolean include, String criterion, @Nullable Integer budget) {
    String suffix = include ? " (withdrawn=include)" : "";
    shapes.add(
        new Shape(
            "GET /v1/reports snapshotId" + suffix,
            criterion,
            budget,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?snapshotId="
                        + enc(report(r, include).subject().snapshotId())
                        + include(include))));
    shapes.add(
        new Shape(
            "GET /v1/reports assetId" + suffix,
            criterion,
            budget,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?assetId="
                        + enc(report(r, include).subject().assetId())
                        + include(include))));
    shapes.add(
        new Shape(
            "GET /v1/reports representationId" + suffix,
            criterion,
            budget,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?representationId="
                        + enc(report(r, include).subject().representationId())
                        + include(include))));
    shapes.add(
        new Shape(
            "GET /v1/reports digest + digestKind" + suffix,
            criterion,
            budget,
            200,
            true,
            r -> {
              DataSet.Subject s = report(r, include).subject();
              return Shape.Request.get(
                  "/v1/reports?digest="
                      + s.digest()
                      + "&digestKind="
                      + s.digestKind()
                      + include(include));
            }));
    shapes.add(
        new Shape(
            "GET /v1/reports snapshotId, 10,000-report snapshot" + suffix,
            criterion,
            budget,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?snapshotId=" + enc(big().snapshotId()) + include(include))));
  }

  private String statementsBody(DataSet.Profile profile, String snapshotId, boolean include) {
    StringBuilder body = new StringBuilder("{\"statements\":[");
    int[] statements = profile.statements();
    for (int i = 0; i < statements.length; i++) {
      int s = statements[i];
      int d = DataSet.definitionOf(s);
      if (i > 0) {
        body.append(',');
      }
      body.append("{\"definition\":{\"id\":\"")
          .append(DataSet.definitionId(d))
          .append("\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"")
          .append(data.definitionDigest(d))
          .append("\"}},\"parameters\":")
          .append(DataSet.parameters(s))
          .append('}');
    }
    body.append(']');
    if (!snapshotId.isEmpty()) {
      body.append(",\"snapshotId\":\"").append(snapshotId).append('"');
    }
    if (include) {
      body.append(",\"withdrawn\":\"include\"");
    }
    return body.append('}').toString();
  }

  private void requirements(
      List<Shape> shapes, boolean include, String criterion, @Nullable Integer budget) {
    String suffix = include ? " (withdrawn=include)" : "";
    shapes.add(
        new Shape(
            "GET /v1/reports profile + snapshotId" + suffix,
            criterion,
            budget,
            200,
            true,
            r -> {
              DataSet.Subject s = report(r, include).subject();
              DataSet.Profile p = data.profile(data.activeProfileOf(s.theme(), r));
              return Shape.Request.get(
                  "/v1/reports?profile="
                      + enc(p.id())
                      + "&profileDigest="
                      + p.digest()
                      + "&snapshotId="
                      + enc(s.snapshotId())
                      + include(include));
            }));
    shapes.add(
        new Shape(
            "GET /v1/reports profile + snapshotId, 10,000-report snapshot" + suffix,
            criterion,
            budget,
            200,
            true,
            r -> {
              DataSet.Profile p = data.profile(data.activeProfileOf(big().theme(), r));
              return Shape.Request.get(
                  "/v1/reports?profile="
                      + enc(p.id())
                      + "&profileDigest="
                      + p.digest()
                      + "&snapshotId="
                      + enc(big().snapshotId())
                      + include(include));
            }));
    shapes.add(
        new Shape(
            "POST /v1/reports/search 50 statements + snapshotId" + suffix,
            criterion,
            budget,
            200,
            true,
            r -> {
              DataSet.Subject s = report(r, include).subject();
              DataSet.Profile p = data.profile(data.activeProfileOf(s.theme(), r));
              return search(statementsBody(p, s.snapshotId(), include));
            }));
    shapes.add(
        new Shape(
            "POST /v1/reports/search 50 statements + snapshotId, 10,000-report snapshot" + suffix,
            criterion,
            budget,
            200,
            true,
            r -> {
              DataSet.Profile p = data.profile(data.activeProfileOf(big().theme(), r));
              return search(statementsBody(p, big().snapshotId(), include));
            }));
  }

  private static Shape.Request search(String body) {
    return Shape.Request.post(
        "/v1/reports/search", body.getBytes(StandardCharsets.UTF_8), "application/json", null);
  }

  private String reportDigest(SplittableRandom random) {
    return ctx.seeded().reportDigest(report(random, true).slot());
  }

  private void pinned(List<Shape> shapes) {
    String c = "AC-11";
    Integer b = PINNED_BUDGET_MS;
    shapes.add(
        new Shape(
            "GET /artifacts/sha256/{hex} report",
            c,
            b,
            200,
            false,
            r -> Shape.Request.get("/artifacts/sha256/" + reportDigest(r))));
    shapes.add(
        new Shape(
            "GET /artifacts/sha256/{hex} profile",
            c,
            b,
            200,
            false,
            r ->
                Shape.Request.get(
                    "/artifacts/sha256/" + data.profile(r.nextInt(config.profiles())).digest())));
    shapes.add(
        new Shape(
            "GET /artifacts/sha256/{hex} definition",
            c,
            b,
            200,
            false,
            r ->
                Shape.Request.get(
                    "/artifacts/sha256/"
                        + data.definitionDigest(r.nextInt(config.definitions())))));
  }

  private void ingest(List<Shape> shapes) {
    shapes.add(
        new Shape(
            "POST /v1/reports (issuer JWKS cached)",
            "AC-12",
            INGEST_BUDGET_MS,
            201,
            false,
            r ->
                Shape.Request.post(
                    "/v1/reports",
                    data.ingestJws(
                        ctx.ingested().getAndIncrement(), ctx.testIssuer(), ctx.testKey()),
                    "application/vc+jwt",
                    ctx.publishToken().get())));
  }

  private void others(List<Shape> shapes) {
    String c = "AC-14";
    shapes.add(
        new Shape(
            "POST /v1/reports/search 50 statements, no binding filter",
            c,
            null,
            200,
            true,
            r -> {
              DataSet.Profile p = data.profile(data.activeProfileOf(r.nextInt(config.themes()), r));
              return search(statementsBody(p, "", false));
            }));
    shapes.add(
        new Shape(
            "GET /v1/reports issuer",
            c,
            null,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?issuer=" + enc(data.issuerUri(report(r, false).issuer())))));
    shapes.add(
        new Shape(
            "GET /v1/reports definition",
            c,
            null,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?definition="
                        + enc(DataSet.definitionId(r.nextInt(config.definitions()))))));
    shapes.add(
        new Shape(
            "GET /v1/reports definition + parameters",
            c,
            null,
            200,
            true,
            r -> {
              int s = r.nextInt(config.definitions() * PerfConfig.LEVELS);
              return Shape.Request.get(
                  "/v1/reports?definition="
                      + enc(DataSet.definitionId(DataSet.definitionOf(s)))
                      + "&parameters="
                      + enc(DataSet.parameters(s)));
            }));
    shapes.add(
        new Shape(
            "GET /v1/reports first page",
            c,
            null,
            200,
            true,
            r -> Shape.Request.get("/v1/reports")));
    shapes.add(
        new Shape(
            "GET /v1/reports page with cursor",
            c,
            null,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/reports?cursor="
                        + enc(ctx.cursors().get(r.nextInt(ctx.cursors().size()))))));
    shapes.add(
        new Shape(
            "GET /v1/profiles purpose",
            c,
            null,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/profiles?purpose=" + enc(DataSet.purpose(r.nextInt(config.purposes()))))));
    shapes.add(
        new Shape(
            "GET /v1/profiles definition",
            c,
            null,
            200,
            true,
            r ->
                Shape.Request.get(
                    "/v1/profiles?definition="
                        + enc(DataSet.definitionId(r.nextInt(config.definitions()))))));
    shapes.add(
        new Shape("GET /v1/issuers", c, null, 200, true, r -> Shape.Request.get("/v1/issuers")));
    shapes.add(
        new Shape(
            "GET /v1/issuers prefix",
            c,
            null,
            200,
            true,
            r -> {
              String issuer = data.issuerUri(r.nextInt(config.issuers()));
              int cut = "https://issuer-".length() + 1;
              return Shape.Request.get(
                  "/v1/issuers?prefix=" + enc(issuer.substring(0, Math.min(cut, issuer.length()))));
            }));
    shapes.add(
        new Shape(
            "GET /v1/artifacts/sha256/{hex} metadata (report)",
            c,
            null,
            200,
            false,
            r -> Shape.Request.get("/v1/artifacts/sha256/" + reportDigest(r))));
    shapes.add(
        new Shape(
            "GET /v1/artifacts versions list (report id)",
            c,
            null,
            200,
            true,
            r -> Shape.Request.get("/v1/artifacts?id=" + enc(report(r, true).id()))));
    shapes.add(
        new Shape(
            "GET /v1/artifacts/resolve (report)",
            c,
            null,
            308,
            false,
            r -> {
              DataSet.Slot slot = report(r, true);
              return Shape.Request.get(
                  "/v1/artifacts/resolve?id="
                      + enc(slot.id())
                      + "&digest="
                      + ctx.seeded().reportDigest(slot.slot()));
            }));
    snapshotBinding(shapes, true, c, null);
    requirements(shapes, true, c, null);
    shapes.add(
        new Shape(
            "GET /artifacts/sha256/{hex} deleted report (410)",
            c,
            null,
            410,
            false,
            r -> {
              int n = r.nextInt(config.deletedSlots());
              return Shape.Request.get(
                  "/artifacts/sha256/" + ctx.seeded().reportDigest(7 + n * config.deleteEvery()));
            }));
  }

  /** Every shape, in the order they are measured. */
  static List<Shape> all(Context ctx) {
    Shapes s = new Shapes(ctx);
    List<Shape> shapes = new ArrayList<>();
    s.snapshotBinding(shapes, false, "AC-9", SNAPSHOT_BUDGET_MS);
    s.requirements(shapes, false, "AC-10", REQUIREMENTS_BUDGET_MS);
    s.pinned(shapes);
    s.ingest(shapes);
    s.others(shapes);
    return shapes;
  }
}
