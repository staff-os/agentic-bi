-- 每个外部快照最近一次刷新的结果。只保存原因代码，不保存外部服务返回的错误文本。
CREATE TABLE snapshot_refresh (
 ds_key VARCHAR(40) PRIMARY KEY REFERENCES data_source(ds_key) ON DELETE CASCADE,
 attempted_at TIMESTAMP WITH TIME ZONE NOT NULL,
 succeeded_at TIMESTAMP WITH TIME ZONE,
 failing_since TIMESTAMP WITH TIME ZONE,
 failures INTEGER NOT NULL DEFAULT 0,
 automatic BOOLEAN NOT NULL,
 reason VARCHAR(16)
);
