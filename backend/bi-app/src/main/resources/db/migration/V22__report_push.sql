-- 已通过审查并投递的周报全文。企业消息只带摘要和链接，全文登录后按计划的可见范围读取。
-- 同一计划的同一次触发只保存一份，重复投递会在写入发件箱前失败。
CREATE TABLE report_document (
 id VARCHAR(40) PRIMARY KEY,
 plan_id VARCHAR(40) NOT NULL REFERENCES report_plan(id) ON DELETE CASCADE,
 fired_at TIMESTAMP WITH TIME ZONE NOT NULL,
 payload TEXT NOT NULL,
 CONSTRAINT ux_report_document UNIQUE (plan_id, fired_at)
);
-- 所属周报。看板订阅、告警和升级前的邮件为空。
ALTER TABLE report_outbox ADD COLUMN report_id VARCHAR(40);
