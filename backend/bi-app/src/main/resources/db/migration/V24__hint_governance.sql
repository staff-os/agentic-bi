-- 每个租户的最大版本号即当前版本。回滚只追加版本，不修改过去的内容。
CREATE TABLE hint_release (
  tenant VARCHAR(64) NOT NULL,
  revision BIGINT NOT NULL,
  proposal VARCHAR(64) NOT NULL,
  payload TEXT NOT NULL,
  PRIMARY KEY (tenant, revision),
  UNIQUE (tenant, proposal)
);
CREATE TABLE hint_proposal (
  tenant VARCHAR(64) NOT NULL,
  id VARCHAR(64) NOT NULL,
  generation BIGINT NOT NULL,
  state VARCHAR(16) NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
  payload TEXT NOT NULL,
  PRIMARY KEY (tenant, id)
);
CREATE INDEX idx_hint_pending ON hint_proposal(tenant,updated_at DESC);
CREATE TABLE hint_replay (
  tenant VARCHAR(64) NOT NULL,
  id VARCHAR(64) NOT NULL,
  proposal VARCHAR(64) NOT NULL,
  payload TEXT NOT NULL,
  PRIMARY KEY (tenant, id),
  FOREIGN KEY (tenant, proposal) REFERENCES hint_proposal(tenant, id)
);
