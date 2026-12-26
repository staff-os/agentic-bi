-- 月度目标，所有计划和明细引用使用租户复合键。
CREATE TABLE IF NOT EXISTS goal_plan (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 scenario VARCHAR(24) NOT NULL,
 month_start DATE NOT NULL,
 metric_key VARCHAR(128) NOT NULL,
 org_system VARCHAR(128) NOT NULL,
 business_zone VARCHAR(80) NOT NULL,
 currency VARCHAR(8) NOT NULL,
 lock_rev BIGINT NOT NULL,
 head_event BIGINT NOT NULL,
 open_rev BIGINT,
 PRIMARY KEY (tenant,plan_id),
 UNIQUE (tenant,scenario,month_start,metric_key,org_system)
);
CREATE TABLE IF NOT EXISTS goal_revision (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 base_event BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL CHECK(kind IN ('SET','WITHDRAW')),
 state VARCHAR(20) NOT NULL,
 workflow_rev BIGINT NOT NULL,
 caliber_id VARCHAR(180) NOT NULL,
 dataset_ref VARCHAR(128) NOT NULL,
 binding_digest VARCHAR(64) NOT NULL,
 org_rev VARCHAR(64) NOT NULL,
 source_batch VARCHAR(96) NOT NULL,
 content_digest VARCHAR(64) NOT NULL,
 creator VARCHAR(128) NOT NULL,
 submitted_by VARCHAR(128),
 approved_by VARCHAR(128),
 reason VARCHAR(256) NOT NULL,
 PRIMARY KEY (tenant,plan_id,rev),
 FOREIGN KEY (tenant,plan_id) REFERENCES goal_plan(tenant,plan_id)
);
CREATE TABLE IF NOT EXISTS goal_line (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 org_id VARCHAR(96) NOT NULL,
 parent_id VARCHAR(96),
 amount DECIMAL(24,2) NOT NULL CHECK(amount>=0),
 coverage_kind VARCHAR(16) NOT NULL,
 org_binding_ref VARCHAR(64) NOT NULL,
 PRIMARY KEY (tenant,plan_id,rev,org_id),
 FOREIGN KEY (tenant,plan_id,rev) REFERENCES goal_revision(tenant,plan_id,rev)
);
CREATE TABLE IF NOT EXISTS goal_org_member (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 org_id VARCHAR(96) NOT NULL,
 member_id VARCHAR(96) NOT NULL,
 dimension_value_ref VARCHAR(96) NOT NULL,
 PRIMARY KEY (tenant,plan_id,rev,org_id,member_id),
 FOREIGN KEY (tenant,plan_id,rev,org_id) REFERENCES goal_line(tenant,plan_id,rev,org_id)
);
CREATE TABLE IF NOT EXISTS goal_curve (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 org_id VARCHAR(96) NOT NULL,
 business_date DATE NOT NULL,
 planned_cumulative DECIMAL(24,2) NOT NULL CHECK(planned_cumulative>=0),
 PRIMARY KEY (tenant,plan_id,rev,org_id,business_date),
 FOREIGN KEY (tenant,plan_id,rev,org_id) REFERENCES goal_line(tenant,plan_id,rev,org_id)
);
CREATE TABLE IF NOT EXISTS goal_event (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 event_no BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL,
 published_at TIMESTAMP WITH TIME ZONE NOT NULL,
 effective_at TIMESTAMP WITH TIME ZONE NOT NULL,
 actor VARCHAR(128) NOT NULL,
 decision_ref BIGINT NOT NULL,
 PRIMARY KEY (tenant,plan_id,event_no),
 UNIQUE(tenant,plan_id,rev),
 FOREIGN KEY (tenant,plan_id,rev) REFERENCES goal_revision(tenant,plan_id,rev)
);
CREATE INDEX IF NOT EXISTS goal_time ON goal_event(tenant,plan_id,effective_at,event_no);
CREATE TABLE IF NOT EXISTS goal_review (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 seq BIGINT NOT NULL,
 operation VARCHAR(20) NOT NULL,
 actor VARCHAR(128) NOT NULL,
 reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL,
 workflow_rev BIGINT NOT NULL,
 content_digest VARCHAR(64) NOT NULL,
 PRIMARY KEY(tenant,plan_id,rev,seq),
 FOREIGN KEY (tenant,plan_id,rev) REFERENCES goal_revision(tenant,plan_id,rev)
);
CREATE TABLE IF NOT EXISTS goal_grant (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 principal_type VARCHAR(8) NOT NULL,
 principal_id VARCHAR(128) NOT NULL,
 org_id VARCHAR(96) NOT NULL,
 permission VARCHAR(16) NOT NULL,
 expires_at TIMESTAMP WITH TIME ZONE,
 rev BIGINT NOT NULL,
 PRIMARY KEY(tenant,plan_id,principal_type,principal_id,org_id,permission),
 FOREIGN KEY (tenant,plan_id) REFERENCES goal_plan(tenant,plan_id)
);
CREATE TABLE IF NOT EXISTS goal_request (
 tenant VARCHAR(64) NOT NULL,
 actor VARCHAR(128) NOT NULL,
 operation VARCHAR(32) NOT NULL,
 idempotency_key VARCHAR(100) NOT NULL,
 payload_digest VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant,actor,operation,idempotency_key),
 FOREIGN KEY (tenant,plan_id) REFERENCES goal_plan(tenant,plan_id)
);
CREATE TABLE IF NOT EXISTS goal_preview (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 preview_id VARCHAR(40) NOT NULL,
 actor VARCHAR(128) NOT NULL,
 lock_rev BIGINT NOT NULL,
 digest VARCHAR(64) NOT NULL,
 expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant,plan_id,preview_id),
 FOREIGN KEY (tenant,plan_id) REFERENCES goal_plan(tenant,plan_id)
);
CREATE INDEX IF NOT EXISTS goal_preview_expiry ON goal_preview(tenant,expires_at);
