-- 定时同步支持按小时、按天和按周。已有设置保持每天执行。
ALTER TABLE datasource_sync_schedule ADD COLUMN frequency VARCHAR(8) NOT NULL DEFAULT 'DAILY';
ALTER TABLE datasource_sync_schedule ADD COLUMN every_hours INTEGER NOT NULL DEFAULT 6;
ALTER TABLE datasource_sync_schedule ADD COLUMN weekday INTEGER NOT NULL DEFAULT 1;

-- 每个数据源最近一次元数据同步。同一数据源同时只有一个执行中的同步。
CREATE TABLE data_source_sync (
 ds_key VARCHAR(40) PRIMARY KEY REFERENCES data_source(ds_key) ON DELETE CASCADE,
 state VARCHAR(16) NOT NULL,
 automatic BOOLEAN NOT NULL,
 started_by VARCHAR(128) NOT NULL,
 started_at TIMESTAMP WITH TIME ZONE NOT NULL,
 finished_at TIMESTAMP WITH TIME ZONE,
 message VARCHAR(500),
 failures INTEGER NOT NULL,
 failing_since TIMESTAMP WITH TIME ZONE,
 affected TEXT NOT NULL
);

-- 连接巡检的连续失败情况，恢复后删除。
CREATE TABLE data_source_health (
 ds_key VARCHAR(40) PRIMARY KEY REFERENCES data_source(ds_key) ON DELETE CASCADE,
 failures INTEGER NOT NULL,
 failing_since TIMESTAMP WITH TIME ZONE NOT NULL
);

-- 文件源读取的工作表和当前文件名，以及被替换的历史内容。
ALTER TABLE file_source ADD COLUMN sheet VARCHAR(100);
ALTER TABLE file_source ADD COLUMN file_name VARCHAR(255);
CREATE TABLE file_source_version (
 ds_key VARCHAR(40) NOT NULL REFERENCES file_source(ds_key) ON DELETE CASCADE,
 revision BIGINT NOT NULL,
 payload TEXT NOT NULL,
 file_name VARCHAR(255),
 row_count INTEGER NOT NULL,
 saved_by VARCHAR(128) NOT NULL,
 saved_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (ds_key, revision)
);
