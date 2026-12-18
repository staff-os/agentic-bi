package io.staffos.freshness;

import java.util.List;

/** Tells the people responsible that a dataset is affected by a change in its data source. */
@FunctionalInterface
public interface FreshnessNotifier {

  FreshnessNotifier NONE = (tenant, dataSource, dataSourceName, dataset, problems) -> {};

  /**
   * A data source's synced structure no longer has what a published dataset uses.
   *
   * @param problems what is missing, one line each, e.g. "表 dim_region 缺少列 area（字段 大区）"
   */
  void structureChanged(
      String tenant,
      String dataSource,
      String dataSourceName,
      io.staffos.semantic.model.Dataset dataset,
      List<String> problems);
}
