-- 批准时被替换的口径版本，用来还原口径时间线。口径生效日期保存在 definition 中。
-- 升级前的记录保持为空：这些版本没有生效日期，不产生口径变化提示。
ALTER TABLE metric_caliber_change ADD COLUMN replaced_caliber VARCHAR(80);
