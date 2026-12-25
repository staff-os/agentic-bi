-- 对话沉淀卡片。口径修改提交评审后，进度以 metric_caliber_change 为准，这里只保留提交时的状态。
CREATE TABLE settlement_card (
  id           VARCHAR(64)  PRIMARY KEY,
  tenant       VARCHAR(64)  NOT NULL,
  card_type    VARCHAR(32)  NOT NULL,
  title        VARCHAR(500) NOT NULL,
  proposal     TEXT         NOT NULL,
  -- 用户原话，只给本租户管理员看；会话删除后清空。
  evidence     TEXT         NOT NULL,
  session_id   VARCHAR(128) NOT NULL,
  proposed_by  VARCHAR(128) NOT NULL,
  status       VARCHAR(16)  NOT NULL,
  confirmed_by VARCHAR(128),
  caliber_id   VARCHAR(80),
  replay       TEXT,
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_settlement_card_tenant ON settlement_card (tenant, created_at);
CREATE INDEX idx_settlement_card_session ON settlement_card (tenant, session_id);
