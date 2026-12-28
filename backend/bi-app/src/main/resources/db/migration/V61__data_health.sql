-- 只记录看板版本、服务端取数时间和结果分类，批次摘要不含可反查的浏览器或账号标识。
CREATE TABLE diagnostic_widget (
  tenant VARCHAR(64) NOT NULL,
  dashboard_id VARCHAR(40) NOT NULL REFERENCES dashboard(id) ON DELETE CASCADE,
  revision INT NOT NULL,
  batch_key VARCHAR(64) NOT NULL,
  kind VARCHAR(12) NOT NULL,
  started_at BIGINT NOT NULL,
  ended_at BIGINT NOT NULL,
  elapsed_ms BIGINT NOT NULL,
  outcome VARCHAR(16) NOT NULL
);
CREATE INDEX diagnostic_widget_time ON diagnostic_widget(tenant, started_at);
CREATE INDEX diagnostic_widget_board ON diagnostic_widget(dashboard_id);
CREATE INDEX diagnostic_widget_retention ON diagnostic_widget(started_at);

-- 口径审批、回退实际切换时的版本对。禁止从相邻版本号推测原口径。
CREATE TABLE diagnostic_caliber (
  tenant VARCHAR(64) NOT NULL,
  metric_key VARCHAR(128) NOT NULL,
  from_version INT,
  to_version INT NOT NULL,
  rolled_back BOOLEAN NOT NULL,
  switched_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX diagnostic_caliber_time ON diagnostic_caliber(tenant, switched_at);
CREATE INDEX diagnostic_caliber_retention ON diagnostic_caliber(switched_at);
