-- 每个租户只有一把预算行锁。费用按调用开始时的价目固定，删除会话不撤销支出。
CREATE TABLE model_budget (
    tenant VARCHAR(64) PRIMARY KEY,
    revision BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL,
    monthly_limit NUMERIC(18,6) NOT NULL,
    warn_percent INTEGER NOT NULL,
    input_limit INTEGER NOT NULL,
    output_limit INTEGER NOT NULL,
    allow_rules BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE model_budget_period (
    tenant VARCHAR(64) NOT NULL,
    period_key VARCHAR(7) NOT NULL,
    spent NUMERIC(32,12) NOT NULL DEFAULT 0,
    reserved NUMERIC(32,12) NOT NULL DEFAULT 0,
    in_flight BIGINT NOT NULL DEFAULT 0,
    settled BIGINT NOT NULL DEFAULT 0,
    unknown_count BIGINT NOT NULL DEFAULT 0,
    blocked BIGINT NOT NULL DEFAULT 0,
    last_block VARCHAR(32) NOT NULL DEFAULT '',
    PRIMARY KEY (tenant,period_key)
);
CREATE TABLE model_budget_hold (
    id VARCHAR(36) PRIMARY KEY,
    tenant VARCHAR(64) NOT NULL,
    period_key VARCHAR(7) NOT NULL,
    reserved NUMERIC(32,12) NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_budget_hold ON model_budget_hold(tenant,period_key);
