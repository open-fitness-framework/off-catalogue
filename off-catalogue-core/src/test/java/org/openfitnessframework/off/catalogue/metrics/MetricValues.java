package org.openfitnessframework.off.catalogue.metrics;

import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;

/** Reads metric values in tests. */
public final class MetricValues {

  private MetricValues() {}

  /**
   * The number of observations of a histogram with these label values.
   *
   * @param histogram the histogram
   * @param labelValues its label values, in order
   * @return the count, 0 if never observed
   */
  public static long count(Histogram histogram, String... labelValues) {
    HistogramSnapshot snapshot = histogram.collect();
    for (HistogramSnapshot.HistogramDataPointSnapshot point : snapshot.getDataPoints()) {
      boolean matches = point.getLabels().size() == labelValues.length;
      for (int i = 0; matches && i < labelValues.length; i++) {
        matches = point.getLabels().getValue(i).equals(labelValues[i]);
      }
      if (matches) {
        return point.getCount();
      }
    }
    return 0;
  }
}
