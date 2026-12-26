-- 会话和看板只保存不含金额、组织名称的引用，读取时重验计划与实绩权限。
CREATE TABLE IF NOT EXISTS goal_reference (
 tenant VARCHAR(64) NOT NULL,
 ref_id VARCHAR(40) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 request_body TEXT NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (tenant,ref_id),
 FOREIGN KEY (tenant,plan_id) REFERENCES goal_plan(tenant,plan_id)
);
CREATE TABLE IF NOT EXISTS goal_assurance (
 tenant VARCHAR(64) NOT NULL,
 plan_id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 org_id VARCHAR(96) NOT NULL,
 through_date DATE NOT NULL,
 data_through DATE NOT NULL,
 batch_ref VARCHAR(64) NOT NULL,
 attestation VARCHAR(80) NOT NULL,
 run_id VARCHAR(40),
 actor VARCHAR(128) NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (tenant,plan_id,rev,org_id,through_date,batch_ref),
 FOREIGN KEY (tenant,plan_id,rev,org_id) REFERENCES goal_line(tenant,plan_id,rev,org_id)
);
