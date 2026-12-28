-- 周期与触发来源共同定位运行。历史任务不从文本推断手动或定时。
CREATE TABLE task_cycle (
    tenant VARCHAR(64) NOT NULL,
    task_id VARCHAR(40) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    fired_at TIMESTAMP WITH TIME ZONE NOT NULL,
    manual BOOLEAN NOT NULL,
    first_due TIMESTAMP WITH TIME ZONE NOT NULL,
    cadence VARCHAR(200) NOT NULL,
    zone VARCHAR(80) NOT NULL,
    phase VARCHAR(20) NOT NULL,
    observed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    requested INT NOT NULL,
    inbox INT NOT NULL,
    PRIMARY KEY (tenant,task_id,fired_at,manual)
);
CREATE INDEX ix_cycle_window ON task_cycle(tenant,fired_at);
CREATE INDEX ix_cycle_retention ON task_cycle(fired_at);
ALTER TABLE report_plan ADD COLUMN diagnostic_tenant VARCHAR(64);
CREATE INDEX ix_plan_diagnostic_tenant ON report_plan(diagnostic_tenant);
ALTER TABLE report_outbox ADD COLUMN prior_attempts BIGINT NOT NULL DEFAULT 0;
ALTER TABLE report_outbox ADD COLUMN diagnostic_due TIMESTAMP WITH TIME ZONE;
ALTER TABLE report_outbox ADD COLUMN diagnostic_manual BOOLEAN;
CREATE INDEX ix_outbox_cycle ON report_outbox(schedule_id,diagnostic_due,diagnostic_manual);
CREATE INDEX ix_outbox_period ON report_outbox(schedule_id,created_at);
