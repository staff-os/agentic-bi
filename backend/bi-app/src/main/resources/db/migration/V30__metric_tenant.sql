-- 指标定义和口径变更归提出它的租户所有。升级前的记录没有租户，归属按所依赖的数据集推断。
ALTER TABLE metric_definition ADD COLUMN tenant VARCHAR(64);
ALTER TABLE metric_caliber_change ADD COLUMN tenant VARCHAR(64);
