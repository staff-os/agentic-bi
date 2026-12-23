-- 用户组对应的企业用户组名称，以及每个人最近一次单点登录时所在的企业用户组。
ALTER TABLE perm_group ADD COLUMN external_groups TEXT;

CREATE TABLE perm_external (
  tenant      VARCHAR(64)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  names       TEXT         NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, user_id)
);
