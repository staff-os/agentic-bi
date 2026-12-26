-- 旧检查只有最近一次结果，无法推断其版本和覆盖范围，等待重新检查。
ALTER TABLE dataset_quality ADD COLUMN rule_rev BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE dataset_quality ADD COLUMN applied_binding VARCHAR(64);
ALTER TABLE dataset_quality ADD COLUMN next_seq BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE dataset_quality ADD COLUMN applied_seq BIGINT DEFAULT 0 NOT NULL;

-- 不保存实际值、错误明文、字段和行数。检查开始时分配序号，完成时才有 checked_at。
CREATE TABLE quality_run (
 tenant VARCHAR(64) NOT NULL,
 dataset VARCHAR(128) NOT NULL,
 seq BIGINT NOT NULL,
 rule_rev BIGINT NOT NULL,
 binding_rev VARCHAR(64) NOT NULL,
 scope_kind VARCHAR(12) NOT NULL,
 business_day DATE,
 started_at TIMESTAMP WITH TIME ZONE NOT NULL,
 checked_at TIMESTAMP WITH TIME ZONE,
 source_epoch TIMESTAMP WITH TIME ZONE,
 outcome VARCHAR(16) NOT NULL,
 reason VARCHAR(32) NOT NULL,
 applied BOOLEAN DEFAULT FALSE NOT NULL,
 PRIMARY KEY (tenant, dataset, seq),
 FOREIGN KEY (tenant, dataset) REFERENCES dataset_quality(tenant, dataset) ON DELETE CASCADE
);
CREATE INDEX quality_run_period ON quality_run(tenant, dataset, rule_rev, business_day, seq);
CREATE INDEX quality_run_age ON quality_run(started_at);
