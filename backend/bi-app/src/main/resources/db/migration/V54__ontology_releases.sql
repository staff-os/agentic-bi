-- 明确定义、验证和发布。一个发布包可同时替换互相依赖的多个修订。
CREATE TABLE ontology_release (
 tenant VARCHAR(64) NOT NULL, id VARCHAR(40) NOT NULL, rev BIGINT NOT NULL,
 manifest TEXT NOT NULL, base_version BIGINT NOT NULL, state VARCHAR(24) NOT NULL,
 request_key VARCHAR(100) NOT NULL, request_hash VARCHAR(64) NOT NULL,
 author VARCHAR(128) NOT NULL, submitted_by VARCHAR(128), reviewed_by VARCHAR(128),
 validation_ref VARCHAR(40), published_rev BIGINT, published_at TIMESTAMP WITH TIME ZONE,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, decision_code VARCHAR(32),
 PRIMARY KEY (tenant,id), UNIQUE(tenant,author,request_key)
);
CREATE INDEX releases_timeline ON ontology_release(tenant,created_at);
CREATE TABLE ontology_validation (
 tenant VARCHAR(64) NOT NULL, run_id VARCHAR(40) NOT NULL, bundle_id VARCHAR(40) NOT NULL,
 bundle_rev BIGINT NOT NULL, mode VARCHAR(12) NOT NULL, actor VARCHAR(128) NOT NULL,
 request_key VARCHAR(100) NOT NULL, request_hash VARCHAR(64) NOT NULL, access_ref VARCHAR(64) NOT NULL,
 state VARCHAR(24) NOT NULL, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 valid_until TIMESTAMP WITH TIME ZONE NOT NULL, finished_at TIMESTAMP WITH TIME ZONE,
 summary TEXT, binding_ref VARCHAR(64), request_json TEXT NOT NULL,
 PRIMARY KEY(tenant,run_id), UNIQUE(tenant,actor,request_key),
 FOREIGN KEY (tenant,bundle_id) REFERENCES ontology_release(tenant,id)
);
CREATE TABLE ontology_edge (
 tenant VARCHAR(64) NOT NULL, id VARCHAR(36) NOT NULL, rev BIGINT NOT NULL, role VARCHAR(24) NOT NULL,
 position_index INTEGER NOT NULL,target_kind VARCHAR(24) NOT NULL,target_id VARCHAR(128) NOT NULL,
 target_rev VARCHAR(128) NOT NULL,
 PRIMARY KEY(tenant,id,rev,role,position_index),
 FOREIGN KEY (tenant,id,rev) REFERENCES ontology_revision(tenant,id,rev) ON DELETE CASCADE
);
CREATE INDEX ontology_edge_back ON ontology_edge(tenant,target_kind,target_id,target_rev);
CREATE TABLE ontology_certificate (
 tenant VARCHAR(64) NOT NULL,id VARCHAR(36) NOT NULL,rev BIGINT NOT NULL, observed VARCHAR(48) NOT NULL,
 binding_ref VARCHAR(64) NOT NULL,metrics_json TEXT NOT NULL,bundle_id VARCHAR(40) NOT NULL,
 valid_until TIMESTAMP WITH TIME ZONE NOT NULL, issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant,id,rev,observed),
 FOREIGN KEY (tenant,bundle_id) REFERENCES ontology_release(tenant,id)
);
CREATE TABLE ontology_mode (
 tenant VARCHAR(64) NOT NULL, revision BIGINT NOT NULL, mode VARCHAR(16) NOT NULL,
 actor VARCHAR(128) NOT NULL,changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant,revision)
);
CREATE TABLE ontology_outcome (
 tenant VARCHAR(64) NOT NULL, release_id VARCHAR(40) NOT NULL, business_day DATE NOT NULL,
 cohort VARCHAR(80) NOT NULL, mode VARCHAR(16) NOT NULL, eligible BIGINT NOT NULL, resolved BIGINT NOT NULL,
 clarified BIGINT NOT NULL, corrected BIGINT NOT NULL, reviewed BIGINT NOT NULL, wrong_count BIGINT NOT NULL,
 unresolved BIGINT NOT NULL,
 PRIMARY KEY(tenant,release_id,business_day,cohort,mode)
);

CREATE TABLE ontology_release_event (
 tenant VARCHAR(64) NOT NULL, bundle_id VARCHAR(40) NOT NULL, rev BIGINT NOT NULL,
 actor VARCHAR(128) NOT NULL, state VARCHAR(24) NOT NULL, happened_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant,bundle_id,rev),
 FOREIGN KEY (tenant,bundle_id) REFERENCES ontology_release(tenant,id)
);
CREATE INDEX ontology_cert_by_release ON ontology_certificate(tenant,bundle_id);
