package io.staffos.semantic.service;

import java.util.List;

/**
 * Supplies assets outside the semantic layer (dashboards, reports, subscriptions) that depend on a
 * metric, so change impact analysis can list them and their owners can be told about changes.
 */
@FunctionalInterface
public interface DependentAssetProvider {
    /** The tenant's assets that use the metric, as {@code kind:id} strings. */
    List<String> assetsUsing(String metricKey, String tenant);

    /** Assets of every tenant that use the metric, with who owns them; callers keep their own. */
    default List<AssetUse> usesOf(String metricKey) {
        return List.of();
    }

    /**
     * One asset that uses a metric.
     *
     * @param kind dashboard, subscription or alert
     * @param id asset id
     * @param title display name
     * @param owner who created it, to be told about changes
     * @param tenant tenant of the asset
     * @param shared true when everyone in the tenant may see it (a published, shared dashboard)
     */
    record AssetUse(
            String kind, String id, String title, String owner, String tenant, boolean shared) {}
}
