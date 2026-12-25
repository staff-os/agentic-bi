package io.staffos.query.result;

import java.util.List;

/** Supplies the freshness of datasets for results; implemented by the freshness module. */
@FunctionalInterface
public interface FreshnessLookup {

    /** No freshness information. */
    FreshnessLookup NONE = (tenant, datasets) -> List.of();

    /** Freshness of the given datasets, in the given order; unknown datasets are left out. */
    List<DataFreshness> of(String tenant, List<String> datasets);
}
