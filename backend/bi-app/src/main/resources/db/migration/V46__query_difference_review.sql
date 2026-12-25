-- 编辑差异的后续处理。metrics 为编辑后查询使用的指标标识（按字母排序，逗号分隔），不含问句和过滤取值；升级前的记录为空。
ALTER TABLE semantic_query_difference ADD COLUMN metrics VARCHAR(1000) DEFAULT '' NOT NULL;

-- 已处理的模式在再次出现前不再列出；已忽略的模式一直不列出，直到恢复。
CREATE TABLE semantic_query_difference_review (
 tenant VARCHAR(64) NOT NULL,
 signature VARCHAR(64) NOT NULL,
 dataset_key VARCHAR(128) NOT NULL,
 metrics VARCHAR(1000) NOT NULL,
 state VARCHAR(16) NOT NULL,
 reviewed_by VARCHAR(128) NOT NULL,
 reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant, signature, dataset_key, metrics)
);
