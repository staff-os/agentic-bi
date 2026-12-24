-- 按小时更新的数据集记录最新数据所在的小时，业务时区。按天更新的数据集为空。
ALTER TABLE dataset_freshness ADD COLUMN latest_at TIMESTAMP;
