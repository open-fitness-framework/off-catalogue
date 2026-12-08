package org.openfitnessframework.off.catalogue.e2e.perf;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** AC-21, EC-10: the order of reading into memory and the table list of the query. */
class AtRestTest {

  @Test
  void readsTheLargestRelationsFirstSoThatIndexesAndSmallTablesStayInMemory() {
    List<AtRest.Relation> relations =
        List.of(
            new AtRest.Relation(1, "report_entry_asset", 40_000_000),
            new AtRest.Relation(2, "report_statement", 3_000_000_000L),
            new AtRest.Relation(3, "issuer", 200_000),
            new AtRest.Relation(4, "pg_toast.pg_toast_16400", 2_500_000_000L),
            new AtRest.Relation(5, "report_entry_snapshot", 40_000_000));
    assertThat(AtRest.largestFirst(relations))
        .extracting(AtRest.Relation::name)
        .containsExactly(
            "report_statement",
            "pg_toast.pg_toast_16400",
            "report_entry_asset",
            "report_entry_snapshot",
            "issuer");
  }

  @Test
  void quotesTheTableNamesAsStringLiterals() {
    assertThat(AtRest.inList(List.of("report", "report_entry")))
        .isEqualTo("'report', 'report_entry'");
    assertThat(AtRest.inList(List.of("o'dd"))).isEqualTo("'o''dd'");
  }
}
