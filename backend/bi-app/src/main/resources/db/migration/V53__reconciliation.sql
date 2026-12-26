-- 金额和分组原值仅在请求执行期间使用。表中只留版本、可见范围摘要与核对计数。
CREATE TABLE reconciliation_spec (
 tenant VARCHAR(64) NOT NULL,
 id VARCHAR(40) NOT NULL,
 rev BIGINT NOT NULL,
 owner VARCHAR(128) NOT NULL,
 definition TEXT NOT NULL,
 state VARCHAR(20) NOT NULL,
 batch_ref VARCHAR(64) NOT NULL,
 scope_ref VARCHAR(64) NOT NULL,
 frozen_by VARCHAR(128),
 attestation VARCHAR(128),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 frozen_at TIMESTAMP WITH TIME ZONE,
 PRIMARY KEY (tenant,id,rev)
);
CREATE INDEX reconciliation_list ON reconciliation_spec(tenant,created_at);
CREATE TABLE reconciliation_run (
 tenant VARCHAR(64) NOT NULL,
 id VARCHAR(40) NOT NULL,
 spec_id VARCHAR(40) NOT NULL,
 spec_rev BIGINT NOT NULL,
 requested_by VARCHAR(128) NOT NULL,
 request_key VARCHAR(100) NOT NULL,
 state VARCHAR(24) NOT NULL,
 access_ref VARCHAR(64) NOT NULL,
 attempt INTEGER NOT NULL,
 lease_until TIMESTAMP WITH TIME ZONE,
 summary TEXT,
 reason VARCHAR(64),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 started_at TIMESTAMP WITH TIME ZONE,
 ended_at TIMESTAMP WITH TIME ZONE,
 PRIMARY KEY (tenant,id),
 UNIQUE(tenant,requested_by,request_key),
 FOREIGN KEY (tenant,spec_id,spec_rev) REFERENCES reconciliation_spec(tenant,id,rev)
);
CREATE INDEX reconciliation_work ON reconciliation_run(state,created_at);
CREATE TABLE reconciliation_lane (
 tenant VARCHAR(64) PRIMARY KEY,
 run_id VARCHAR(40),
 lease_until TIMESTAMP WITH TIME ZONE
);
