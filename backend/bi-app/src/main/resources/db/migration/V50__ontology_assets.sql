-- 一个定义一个发布包。工作流版本用于并发控制，内容版本仅在用户保存草稿时递增。
CREATE TABLE ontology_asset (
    tenant VARCHAR(64) NOT NULL,
    id VARCHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    asset_key VARCHAR(63) NOT NULL,
    lock_version BIGINT NOT NULL,
    head_rev BIGINT NOT NULL,
    active_rev BIGINT,
    state VARCHAR(16) NOT NULL,
    validated_version BIGINT,
    submitted_by VARCHAR(128),
    reviewed_by VARCHAR(128),
    PRIMARY KEY (tenant,id),
    UNIQUE (tenant,kind,asset_key)
);

CREATE TABLE ontology_revision (
    tenant VARCHAR(64) NOT NULL,
    id VARCHAR(36) NOT NULL,
    rev BIGINT NOT NULL,
    author VARCHAR(128) NOT NULL,
    definition_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant,id,rev),
    FOREIGN KEY (tenant,id) REFERENCES ontology_asset(tenant,id)
);

-- 每次流转保留当时的校验版本及操作者，不复制字段值或业务行。
CREATE TABLE ontology_transition (
    tenant VARCHAR(64) NOT NULL,
    id VARCHAR(36) NOT NULL,
    lock_version BIGINT NOT NULL,
    rev BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    actor VARCHAR(128) NOT NULL,
    catalog_version BIGINT,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant,id,lock_version),
    FOREIGN KEY (tenant,id,rev) REFERENCES ontology_revision(tenant,id,rev)
);
