-- 启用范围由租户和数据集确定。检查项目只存标识，不存检查原值。
CREATE TABLE quality_policy (
 tenant VARCHAR(64) NOT NULL,
 dataset VARCHAR(128) NOT NULL,
 rev BIGINT NOT NULL,
 mode VARCHAR(24) NOT NULL,
 severity_json TEXT NOT NULL,
 updated_by VARCHAR(128) NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (tenant, dataset),
 FOREIGN KEY (tenant, dataset) REFERENCES dataset_quality(tenant, dataset) ON DELETE CASCADE
);
ALTER TABLE quality_run ADD COLUMN unresolved TEXT;
ALTER TABLE quality_run ADD COLUMN policy_rev BIGINT DEFAULT 0 NOT NULL;
