-- P1 本体增强：脱敏字段值域画像与规则源码溯源（按租户强隔离，兼容 H2 与 PostgreSQL）。
CREATE TABLE field_value_profile (
 tenant VARCHAR(64) NOT NULL,
 data_source VARCHAR(128) NOT NULL,
 table_name VARCHAR(256) NOT NULL,
 column_name VARCHAR(128) NOT NULL,
 data_type VARCHAR(64) NOT NULL,
 protected_column BOOLEAN NOT NULL,
 sampled_rows BIGINT NOT NULL,
 null_count BIGINT NOT NULL,
 distinct_count BIGINT NOT NULL,
 min_value VARCHAR(128),
 max_value VARCHAR(128),
 top_values_json TEXT,
 fallback_codes_json TEXT,
 profiled_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant, data_source, table_name, column_name)
);

CREATE INDEX idx_field_value_profile_table
 ON field_value_profile (tenant, data_source, table_name);

CREATE TABLE semantic_rule_provenance (
 tenant VARCHAR(64) NOT NULL,
 object_kind VARCHAR(32) NOT NULL,
 object_key VARCHAR(256) NOT NULL,
 source_type VARCHAR(32) NOT NULL,
 source_reference VARCHAR(256) NOT NULL,
 source_sql_hash VARCHAR(64) NOT NULL,
 node_fingerprint VARCHAR(64) NOT NULL,
 extracted_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant, object_kind, object_key)
);
