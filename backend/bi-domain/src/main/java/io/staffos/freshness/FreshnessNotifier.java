package io.staffos.freshness;

import java.util.List;

/** Tells the people responsible that a dataset is affected by a change in its data source. */
@FunctionalInterface
public interface FreshnessNotifier {

    FreshnessNotifier NONE = (tenant, dataSource, dataSourceName, dataset, problems) -> {};

    /** A metadata sync ended, whether it was started by hand or by the schedule. */
    default void syncFinished(String tenant, SyncRun run) {}

    /**
     * A data source's synced structure no longer has what a published dataset uses, or has it with
     * another type.
     *
     * @param problems what differs, one line each, e.g. "表 dim_region 缺少列 area（字段 大区）"
     */
    void structureChanged(
            String tenant,
            String dataSource,
            String dataSourceName,
            io.staffos.semantic.model.Dataset dataset,
            List<String> problems);
}
