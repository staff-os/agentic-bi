-- 模式按租户追加，主键保证同一版本的并发修改只有一次成功。
CREATE TABLE hint_mode_change (
  tenant VARCHAR(64) NOT NULL,
  revision BIGINT NOT NULL,
  previous_mode VARCHAR(12) NOT NULL,
  mode VARCHAR(12) NOT NULL,
  actor VARCHAR(128) NOT NULL,
  changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, revision)
);

-- 仅记录服务端决策和关联序号。删除会话同时清除统计，评分以用户最后一次反馈为准。
CREATE TABLE hint_decision (
  tenant VARCHAR(64) NOT NULL,
  session_id VARCHAR(40) NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
  seq BIGINT NOT NULL,
  mode VARCHAR(12) NOT NULL,
  decision VARCHAR(24) NOT NULL,
  changed BOOLEAN NOT NULL,
  happened_at TIMESTAMP WITH TIME ZONE NOT NULL,
  answer_seq BIGINT,
  PRIMARY KEY (tenant, session_id, seq)
);
CREATE INDEX ix_hint_decision_period ON hint_decision(tenant, happened_at);
