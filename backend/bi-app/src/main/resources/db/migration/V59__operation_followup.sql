-- 复核与异常处理只追加固定分类。原始问句、诊断载荷、业务值和复核材料不复制到这里。
CREATE TABLE operation_followup (
    tenant VARCHAR(64) NOT NULL,
    operation_id VARCHAR(36) NOT NULL,
    lane VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL,
    decision VARCHAR(20) NOT NULL,
    basis VARCHAR(24) NOT NULL,
    actor VARCHAR(128) NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY(tenant, operation_id, lane, revision),
    FOREIGN KEY (tenant, operation_id) REFERENCES operation_diagnostic(tenant, id) ON DELETE CASCADE
);
CREATE INDEX ix_operation_window ON operation_diagnostic(tenant, started_at, id);
