-- 数据质量检查项和最近一次结果，按租户保存。结果只有计数，不含业务数据。
CREATE TABLE dataset_quality (
 tenant VARCHAR(64) NOT NULL,
 dataset VARCHAR(128) NOT NULL,
 enabled BOOLEAN NOT NULL,
 rule_json TEXT NOT NULL,
 result_json TEXT,
 updated_by VARCHAR(128) NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant, dataset)
);
