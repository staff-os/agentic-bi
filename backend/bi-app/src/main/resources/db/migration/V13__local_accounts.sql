CREATE TABLE local_account (
  tenant        VARCHAR(64)  NOT NULL,
  username      VARCHAR(64)  NOT NULL,
  password_hash VARCHAR(200) NOT NULL,
  display_name  VARCHAR(128) NOT NULL,
  email         VARCHAR(128),
  roles         TEXT         NOT NULL,
  attrs         TEXT         NOT NULL,
  clearance     INT          NOT NULL DEFAULT 1,
  workspace     VARCHAR(64)  NOT NULL DEFAULT 'w1',
  enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
  created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, username)
);
