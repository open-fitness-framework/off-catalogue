package org.openfitnessframework.off.catalogue.e2e.perf;

/**
 * The size of a data set (AC-4). Every value of the data set is a function of the seed and these
 * numbers.
 *
 * @param seed the seed: the same seed gives the same data set
 * @param slots report slots; every hundredth slot is an equivocating variant of the slot before
 * @param issuers the issuers; issuer 0 holds {@code skew} of the reports
 * @param skew the share of the reports of issuer 0
 * @param definitions the definitions, 5 per theme (each with 20 parameter values: 100 statements)
 * @param profiles the profiles, 50 requirements each, spread evenly over the themes
 * @param purposes the purposes the profiles are spread over
 * @param assets the assets; each has {@code snapshotsPerAsset} snapshots
 * @param snapshotsPerAsset the snapshots of an asset
 * @param bigSnapshotSlots the first slots, which all bind the one big snapshot
 * @param deleteEvery every slot {@code j} with {@code j % deleteEvery == 7} is legally deleted
 */
record PerfConfig(
    long seed,
    int slots,
    int issuers,
    double skew,
    int definitions,
    int profiles,
    int purposes,
    int assets,
    int snapshotsPerAsset,
    int bigSnapshotSlots,
    int deleteEvery) {

  /** The fixed seed of the data set. */
  static final long SEED = 20261207L;

  /** Statements per report. */
  static final int STATEMENTS_PER_REPORT = 10;

  /** Requirements per profile. */
  static final int REQUIREMENTS_PER_PROFILE = 50;

  /** Parameter values per definition. */
  static final int LEVELS = 20;

  /** Definitions per theme. */
  static final int DEFINITIONS_PER_THEME = 5;

  /** Checks the numbers. */
  PerfConfig {
    if (definitions % DEFINITIONS_PER_THEME != 0 || definitions == 0) {
      throw new IllegalArgumentException("definitions must be a multiple of 5");
    }
    if (profiles % (definitions / DEFINITIONS_PER_THEME) != 0) {
      throw new IllegalArgumentException("profiles must be a multiple of the themes");
    }
    if (deleteEvery % 10 != 0 || deleteEvery < 20) {
      throw new IllegalArgumentException("deleteEvery must be a multiple of 10, at least 20");
    }
    if (bigSnapshotSlots > slots || issuers < 1 || assets < 1 || snapshotsPerAsset < 1) {
      throw new IllegalArgumentException("invalid sizes");
    }
  }

  /**
   * The data set of AC-4: 1,000,000 reports with 10 statements, 1 % of the ids with an equivocating
   * variant, 1,000 issuers (one with 20 %), 100,000 snapshots of 20,000 assets plus one with 10,000
   * reports, 500 definitions, 1,000 profiles with 50 requirements, a tenth withdrawn, 5,000
   * deleted.
   */
  static PerfConfig full() {
    return new PerfConfig(SEED, 1_000_000, 1_000, 0.2, 500, 1_000, 50, 20_000, 5, 10_000, 200);
  }

  /**
   * The small data set of AC-5: 100 reports of one issuer (the test issuer), 10 profiles and their
   * definitions, 10 reports and 1 profile withdrawn, 5 reports deleted.
   */
  static PerfConfig small() {
    return new PerfConfig(SEED, 100, 1, 0.2, 50, 10, 5, 20, 2, 20, 20);
  }

  int themes() {
    return definitions / DEFINITIONS_PER_THEME;
  }

  int snapshots() {
    return assets * snapshotsPerAsset;
  }

  /** The index of the big snapshot. */
  int bigSnapshot() {
    return snapshots();
  }

  int deletedSlots() {
    int count = 0;
    for (int j = 7; j < slots; j += deleteEvery) {
      count++;
    }
    return count;
  }
}
