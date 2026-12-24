-- 租户管理员按年导入的节假日安排。没有导入的年份不推测日期。
CREATE TABLE holiday_calendar (
 tenant_id VARCHAR(64) NOT NULL,
 calendar_year INTEGER NOT NULL,
 days TEXT NOT NULL,
 updated_by VARCHAR(128) NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant_id, calendar_year)
);
