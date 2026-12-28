-- 终态凭据与事件一起提交，投递状态只前进。旧事件保持原样。
ALTER TABLE session_event ADD COLUMN operation_id VARCHAR(36);
ALTER TABLE session_event ADD COLUMN operation_terminal TEXT;
ALTER TABLE session_event ADD COLUMN diagnosed_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE session_event ADD COLUMN delivery_level SMALLINT DEFAULT 0 NOT NULL;
ALTER TABLE session_event ADD COLUMN delivery_mode VARCHAR(12);
ALTER TABLE session_event ADD COLUMN first_ms BIGINT;
ALTER TABLE session_event ADD COLUMN render_ms BIGINT;
CREATE INDEX ix_session_operation ON session_event(operation_id, type);
CREATE INDEX ix_session_retention ON session_event(diagnosed_at);

-- 仅存脱敏的过程快照和未产生终态的接收记录。业务数据仍留在原表。
CREATE TABLE operation_diagnostic (
    tenant VARCHAR(64) NOT NULL,
    id VARCHAR(36) NOT NULL,
    owner VARCHAR(128) NOT NULL,
    session_id VARCHAR(40) REFERENCES chat_session(id) ON DELETE CASCADE,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    deadline TIMESTAMP WITH TIME ZONE NOT NULL,
    state VARCHAR(16) NOT NULL,
    summary TEXT NOT NULL,
    PRIMARY KEY (tenant, id)
);
CREATE INDEX ix_diagnostic_due ON operation_diagnostic(state, deadline);
CREATE INDEX ix_diagnostic_time ON operation_diagnostic(started_at);
CREATE INDEX ix_diagnostic_session ON operation_diagnostic(session_id);
