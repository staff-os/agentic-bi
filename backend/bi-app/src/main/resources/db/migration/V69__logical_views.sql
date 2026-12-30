CREATE TABLE logical_view (
    tenant VARCHAR(64) NOT NULL,
    view_key VARCHAR(100) NOT NULL,
    name VARCHAR(120) NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    domain VARCHAR(64) NOT NULL,
    data_source VARCHAR(64) NOT NULL,
    sql_content TEXT NOT NULL,
    columns_json TEXT NOT NULL,
    owner VARCHAR(64) NOT NULL,
    lock_version BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant, view_key)
);

CREATE INDEX idx_logical_view_tenant_domain ON logical_view (tenant, domain);
