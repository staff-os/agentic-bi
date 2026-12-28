-- 仅留存版本摘要和调用计量，不复制用户输入、模型输出、地址或凭据。
CREATE TABLE model_attempt (
    id VARCHAR(36) PRIMARY KEY,
    tenant VARCHAR(64) NOT NULL,
    version_key VARCHAR(64) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    called_at TIMESTAMP WITH TIME ZONE NOT NULL,
    elapsed_ms BIGINT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    retried BOOLEAN NOT NULL,
    fallback BOOLEAN NOT NULL,
    backup BOOLEAN NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    total_tokens BIGINT NOT NULL,
    session_id VARCHAR(40) REFERENCES chat_session(id) ON DELETE CASCADE,
    operation_id VARCHAR(36)
);
CREATE INDEX ix_model_attempt_time ON model_attempt(tenant,called_at);
CREATE INDEX ix_model_attempt_session ON model_attempt(session_id);
CREATE INDEX ix_model_attempt_cleanup ON model_attempt(called_at);

-- 按版本记录每百万 Token 人民币估价。历史价目只追加，不按新价格重算旧请求。
CREATE TABLE model_tariff (
    tenant VARCHAR(64) NOT NULL,
    version_key VARCHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    starts_at TIMESTAMP WITH TIME ZONE NOT NULL,
    input_rate NUMERIC(16,6) NOT NULL,
    output_rate NUMERIC(16,6) NOT NULL,
    PRIMARY KEY(tenant, version_key, revision)
);
