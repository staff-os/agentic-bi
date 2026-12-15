package io.aibi.semantic.service;

import java.util.List;

/**
 * Supplies assets outside the semantic layer (dashboards, reports, subscriptions) that depend on a
 * metric, so change impact analysis can list them.
 */
@FunctionalInterface
public interface DependentAssetProvider {
  /** Assets that use the metric, as {@code kind:id} strings. */
  List<String> assetsUsing(String metricKey);
}
