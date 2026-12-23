-- 账号管理：临时密码须修改、改密或停用后旧登录立即失效、最近登录时间。
ALTER TABLE local_account ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE local_account ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE local_account ADD COLUMN last_login_at TIMESTAMP WITH TIME ZONE;

-- 登录失败计数，多实例共用。bucket 是账号或来源地址的摘要，不保存用户输入的原文。
CREATE TABLE login_attempt (
  bucket       VARCHAR(64) PRIMARY KEY,
  failures     INT NOT NULL,
  window_start TIMESTAMP WITH TIME ZONE NOT NULL,
  locked_until TIMESTAMP WITH TIME ZONE
);
CREATE INDEX ix_login_attempt_window ON login_attempt (window_start);
