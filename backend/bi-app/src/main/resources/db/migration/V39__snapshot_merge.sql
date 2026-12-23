-- 增量合并的外部快照按块保存数据行，file_source.payload 只保留表头和列类型。
CREATE TABLE file_source_part (
  ds_key  VARCHAR(40) NOT NULL REFERENCES file_source(ds_key) ON DELETE CASCADE,
  part    INT         NOT NULL,
  payload TEXT        NOT NULL,
  PRIMARY KEY (ds_key, part)
);
-- full_at 为最近一次全量核对，corrected 为该次核对修正的行数，changed 为最近一次刷新变化的行数。
CREATE TABLE snapshot_merge (
  ds_key    VARCHAR(40) PRIMARY KEY REFERENCES file_source(ds_key) ON DELETE CASCADE,
  full_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  corrected INT NOT NULL,
  changed   INT NOT NULL,
  row_count INT NOT NULL
);
