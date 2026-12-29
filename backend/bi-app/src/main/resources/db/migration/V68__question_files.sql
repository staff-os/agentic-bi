-- 私人问数文件不登记为租户数据源。结构与行内容分开，恢复会话时只读取结构。
CREATE TABLE question_file (
    file_key VARCHAR(48) PRIMARY KEY,
    tenant VARCHAR(64) NOT NULL,
    workspace VARCHAR(128) NOT NULL,
    user_id VARCHAR(128) NOT NULL,
    definition TEXT NOT NULL,
    payload TEXT NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_question_file_expiry ON question_file(expires_at);
CREATE INDEX ix_question_file_owner ON question_file(tenant,workspace,user_id);
