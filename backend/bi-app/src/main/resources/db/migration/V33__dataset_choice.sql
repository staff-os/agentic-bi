-- 自动选数据集的模式，按租户追加。同一版本的并发修改只有一次成功。
CREATE TABLE dataset_choice_mode (
  tenant VARCHAR(64) NOT NULL,
  revision BIGINT NOT NULL,
  mode VARCHAR(12) NOT NULL,
  actor VARCHAR(128) NOT NULL,
  changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, revision)
);

-- 每次判断的结果类别，不含问题原文和数据集名称。删除会话时一并删除。
CREATE TABLE dataset_choice_decision (
  tenant VARCHAR(64) NOT NULL,
  session_id VARCHAR(40) NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
  seq BIGINT NOT NULL,
  mode VARCHAR(12) NOT NULL,
  decision VARCHAR(16) NOT NULL,
  happened_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, session_id, seq)
);
CREATE INDEX ix_dataset_choice_period ON dataset_choice_decision(tenant, happened_at);
