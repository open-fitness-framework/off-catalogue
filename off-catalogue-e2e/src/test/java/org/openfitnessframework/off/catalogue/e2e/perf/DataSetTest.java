package org.openfitnessframework.off.catalogue.e2e.perf;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.ingest.TestReports;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;

/** AC-4: the data set is valid and the same seed gives the same bytes. */
class DataSetTest {

  private static final DataSet FULL = new DataSet(PerfConfig.full(), DataSet::seededIssuer);

  @Test
  void reportsAreAcceptedByOffCoreAndCarryTenDistinctStatementsOfTheirTheme() {
    for (int j : new int[] {0, 98, 99, 10_007, 123_456, 999_999}) {
      DataSet.Slot slot = FULL.slot(j);
      TestReports.IssuerKey key = FULL.key(slot.issuer());
      byte[] jws = FULL.jws(slot);
      Validation<VerifiedReport> verified =
          ReportVerifier.verify(
              jws,
              InMemoryKeyLookup.of(
                  FULL.issuerUri(slot.issuer()),
                  key.kid(),
                  org.openfitnessframework.off.core.jose.P256PublicKey.of(
                      (ECPublicKey) key.pair().getPublic())));
      assertThat(verified.isValid()).as("%s", verified.violations()).isTrue();
      assertThat(verified.value().credential().offReport().assertions()).hasSize(10);
      assertThat(Arrays.stream(slot.statements()).distinct().count()).isEqualTo(10);
      int theme = slot.subject().theme();
      assertThat(Arrays.stream(slot.statements()).map(s -> s / 100).distinct().toArray())
          .containsExactly(theme);
    }
  }

  @Test
  void payloadsAreWrittenInJcsForm() {
    for (int j : new int[] {0, 4, 99, 777_777}) {
      byte[] payload = FULL.payload(FULL.slot(j));
      assertThat(Seeder.payloadJcs(payload))
          .isEqualTo(org.openfitnessframework.off.catalogue.store.Sha256.of(payload).hex());
    }
  }

  @Test
  void theSameSeedGivesTheSameBytes() {
    DataSet other = new DataSet(PerfConfig.full(), DataSet::seededIssuer);
    assertThat(other.jws(other.slot(4242))).isEqualTo(FULL.jws(FULL.slot(4242)));
    assertThat(other.profile(17).document()).isEqualTo(FULL.profile(17).document());
  }

  @Test
  void aVariantHasTheIdIssuerAndSubjectOfItsBaseButAnotherPayload() {
    DataSet.Slot base = FULL.slot(198);
    DataSet.Slot variant = FULL.slot(199);
    assertThat(variant.variant()).isTrue();
    assertThat(variant.id()).isEqualTo(base.id());
    assertThat(variant.issuer()).isEqualTo(base.issuer());
    assertThat(variant.subject()).isEqualTo(base.subject());
    assertThat(FULL.payload(variant)).isNotEqualTo(FULL.payload(base));
  }

  @Test
  void theFullDataSetHasTheProportionsOfAc4() {
    PerfConfig config = PerfConfig.full();
    assertThat(config.deletedSlots()).isEqualTo(5_000);
    assertThat(config.snapshots()).isEqualTo(100_000);
    int withdrawnProfiles = 0;
    for (int i = 0; i < config.profiles(); i++) {
      if (FULL.profile(i).withdrawn()) {
        withdrawnProfiles++;
      }
    }
    assertThat(withdrawnProfiles).isEqualTo(100);
    int issuerZero = 0;
    for (int j = 0; j < 20_000; j++) {
      if (FULL.slot(j).issuer() == 0) {
        issuerZero++;
      }
    }
    assertThat(issuerZero).isBetween(3_600, 4_400);
    assertThat(FULL.slot(9_999).subject().snapshot()).isEqualTo(config.bigSnapshot());
    assertThat(FULL.slot(10_000).subject().snapshot()).isLessThan(config.bigSnapshot());
  }

  @Test
  void everyThemeHasAnActiveProfile() {
    java.util.SplittableRandom random = new java.util.SplittableRandom(1);
    for (int theme = 0; theme < 100; theme++) {
      int i = FULL.activeProfileOf(theme, random);
      assertThat(FULL.profile(i).withdrawn()).isFalse();
      assertThat(FULL.profile(i).theme()).isEqualTo(theme);
    }
  }
}
