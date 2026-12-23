-- 告警触发后的自动归因：按人计数，同一发现只分析一次。result 为空表示正在执行。
CREATE TABLE alert_analysis (
  tenant      VARCHAR(64)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  finding     VARCHAR(64)  NOT NULL,
  made_on     DATE         NOT NULL,
  result      TEXT,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, user_id, finding)
);
CREATE INDEX ix_alert_analysis_day ON alert_analysis (tenant, user_id, made_on);
