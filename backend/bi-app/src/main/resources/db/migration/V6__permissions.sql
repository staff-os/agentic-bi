-- Data permissions. Groups and personal grants add attribute values and clearance to what a user's
-- token carries; dataset policies hold row rules and masked columns (JSON in the format of
-- io.staffos.query.acl.DatasetPolicy). perm_revision grows with every change, so caches on every
-- instance know when to reload.
CREATE TABLE perm_group (
  tenant      VARCHAR(64)  NOT NULL,
  id          VARCHAR(40)  NOT NULL,
  name        VARCHAR(64)  NOT NULL,
  description VARCHAR(200) NOT NULL,
  members     TEXT         NOT NULL,
  attrs       TEXT         NOT NULL,
  clearance   INT,
  version     BIGINT       NOT NULL,
  updated_by  VARCHAR(128) NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, id)
);

CREATE TABLE perm_user_grant (
  tenant      VARCHAR(64)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  attrs       TEXT         NOT NULL,
  clearance   INT,
  updated_by  VARCHAR(128) NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, user_id)
);

CREATE TABLE perm_dataset_policy (
  tenant      VARCHAR(64)  NOT NULL,
  dataset     VARCHAR(128) NOT NULL,
  body        TEXT         NOT NULL,
  version     BIGINT       NOT NULL,
  updated_by  VARCHAR(128) NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, dataset)
);

CREATE TABLE perm_revision (
  tenant      VARCHAR(64)  PRIMARY KEY,
  revision    BIGINT       NOT NULL
);
