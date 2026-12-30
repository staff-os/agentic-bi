-- 领取名额时只短暂持有此行，业务库探测在调度锁之外执行。
ALTER TABLE dataset_model ADD COLUMN from_plan BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE modeling_admission (
    singleton INT PRIMARY KEY
);
INSERT INTO modeling_admission(singleton) VALUES (1);

CREATE TABLE database_modeling_plan (
    id VARCHAR(36) PRIMARY KEY,
    tenant VARCHAR(64) NOT NULL,
    creator VARCHAR(128) NOT NULL,
    access_ref VARCHAR(64) NOT NULL,
    request_key VARCHAR(80) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    source_key VARCHAR(128) NOT NULL,
    attempt VARCHAR(36) NOT NULL,
    state VARCHAR(24) NOT NULL,
    cancel_requested BOOLEAN NOT NULL DEFAULT FALSE,
    lease_until TIMESTAMP WITH TIME ZONE,
    deadline TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    completed INT NOT NULL DEFAULT 0,
    message VARCHAR(256) NOT NULL DEFAULT '',
    spec TEXT NOT NULL,
    review TEXT NOT NULL,
    selection TEXT NOT NULL,
    results TEXT NOT NULL,
    UNIQUE(tenant, creator, request_key)
);
CREATE INDEX ix_modeling_recent ON database_modeling_plan(tenant, creator, created_at);
CREATE INDEX ix_modeling_active ON database_modeling_plan(state, source_key, lease_until);
CREATE INDEX ix_modeling_expiry ON database_modeling_plan(updated_at);
