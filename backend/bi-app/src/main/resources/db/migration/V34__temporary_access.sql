-- 有期限的用户组成员。是否有效在每次请求时按起止时间判断，过期的行不需要清理也不会生效。
CREATE TABLE perm_membership (
  tenant      VARCHAR(64)  NOT NULL,
  group_id    VARCHAR(40)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  starts_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  ends_at     TIMESTAMP WITH TIME ZONE NOT NULL,
  granted_by  VARCHAR(128) NOT NULL,
  notified_at TIMESTAMP WITH TIME ZONE,
  PRIMARY KEY (tenant, group_id, user_id),
  CONSTRAINT fk_membership_group FOREIGN KEY (tenant, group_id)
    REFERENCES perm_group (tenant, id) ON DELETE CASCADE
);
CREATE INDEX ix_perm_membership_end ON perm_membership (ends_at);

-- 申请的天数，空值表示长期。renewal 表示提交时已有临时权限，通过后在原到期时间上顺延。
ALTER TABLE perm_request ADD COLUMN days INT;
ALTER TABLE perm_request ADD COLUMN renewal BOOLEAN DEFAULT FALSE NOT NULL;
