package io.staffos.query.result;

import java.util.List;
import java.util.Set;

/** Supplies the freshness of datasets for results; implemented by the freshness module. */
@FunctionalInterface
public interface FreshnessLookup {

  /** No freshness information. */
  FreshnessLookup NONE = (tenant, datasets) -> List.of();

  /** Freshness of the given datasets, in the given order; unknown datasets are left out. */
  List<DataFreshness> of(String tenant, List<String> datasets);

  /** Aliases of the dataset's joined tables whose keys are no longer unique. */
  default Set<String> repeatedJoins(String dataset) {
    return Set.of();
  }
}
