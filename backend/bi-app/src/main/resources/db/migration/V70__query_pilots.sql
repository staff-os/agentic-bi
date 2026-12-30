-- 多语言召回、多事实与时态扩展按租户独立调整，沿用对象查询的发布及凭证要求。
CREATE TABLE query_pilot_revision (
    tenant VARCHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    language_mode VARCHAR(12) NOT NULL,
    multi_fact BOOLEAN NOT NULL,
    temporal BOOLEAN NOT NULL,
    operator_id VARCHAR(128) NOT NULL,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant, revision)
);
