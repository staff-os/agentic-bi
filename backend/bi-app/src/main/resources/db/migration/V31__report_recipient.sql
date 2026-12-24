-- 周报按收件人权限生成：全文、复核记录和进度都按收件人保存。
-- 按创建者权限生成的周报只有一份，recipient 为空字符串。
ALTER TABLE report_document ADD COLUMN recipient VARCHAR(128) NOT NULL DEFAULT '';
ALTER TABLE report_document DROP CONSTRAINT ux_report_document;
ALTER TABLE report_document
 ADD CONSTRAINT ux_report_document UNIQUE (plan_id, fired_at, recipient);
ALTER TABLE report_review ADD COLUMN recipient VARCHAR(128);
-- 每次运行中每位收件人的进度。实例中断后由下一次调度继续处理未完成的收件人。
CREATE TABLE report_recipient_run (
 plan_id VARCHAR(40) NOT NULL REFERENCES report_plan(id) ON DELETE CASCADE,
 fired_at TIMESTAMP WITH TIME ZONE NOT NULL,
 recipient VARCHAR(128) NOT NULL,
 position INTEGER NOT NULL,
 state VARCHAR(16) NOT NULL,
 started_at TIMESTAMP WITH TIME ZONE,
 detail VARCHAR(500) NOT NULL DEFAULT '',
 report_id VARCHAR(40),
 PRIMARY KEY (plan_id, fired_at, recipient)
);
CREATE INDEX ix_report_recipient_run ON report_recipient_run(state, fired_at);
