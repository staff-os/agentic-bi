ALTER TABLE file_source ADD COLUMN connector VARCHAR(40);
ALTER TABLE report_outbox ADD COLUMN channel VARCHAR(16) NOT NULL DEFAULT 'EMAIL';
ALTER TABLE report_outbox ADD COLUMN route_tenant VARCHAR(64);
ALTER TABLE perm_group ADD COLUMN parent_id VARCHAR(40);
ALTER TABLE perm_group ADD CONSTRAINT fk_department_parent
 FOREIGN KEY (tenant, parent_id) REFERENCES perm_group(tenant, id);
CREATE TABLE perm_request (
 tenant VARCHAR(64) NOT NULL,
 id VARCHAR(40) NOT NULL,
 group_id VARCHAR(40) NOT NULL,
 group_name VARCHAR(64) NOT NULL,
 group_version BIGINT NOT NULL,
 applicant VARCHAR(128) NOT NULL,
 reason VARCHAR(300) NOT NULL,
 state VARCHAR(16) NOT NULL,
 reviewer VARCHAR(128),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 decided_at TIMESTAMP WITH TIME ZONE,
 PRIMARY KEY (tenant,id)
);
CREATE INDEX ix_perm_request ON perm_request(tenant,state,created_at);
