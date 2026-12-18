-- User directory: each user's permissions as last issued at sign-in. Subscriptions and alerts run
-- while users are away and compute every number with these, never with someone else's.
CREATE TABLE user_profile (
  tenant     VARCHAR(64)  NOT NULL,
  user_id    VARCHAR(128) NOT NULL,
  name       VARCHAR(128) NOT NULL,
  email      VARCHAR(200),
  roles      TEXT         NOT NULL,
  attrs      TEXT         NOT NULL,
  clearance  INT          NOT NULL,
  workspace  VARCHAR(64)  NOT NULL,
  seen_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, user_id)
);

-- Subscriptions and alert rules; spec is JSON in the format of io.staffos.monitor.MonitorCodec.
CREATE TABLE monitor_item (
  id            VARCHAR(40)  PRIMARY KEY,
  tenant        VARCHAR(64)  NOT NULL,
  owner         VARCHAR(128) NOT NULL,
  kind          VARCHAR(16)  NOT NULL,
  name          VARCHAR(64)  NOT NULL,
  spec          TEXT         NOT NULL,
  enabled       BOOLEAN      NOT NULL,
  paused_reason VARCHAR(400),
  failures      INT          NOT NULL,
  last_fired    TIMESTAMP WITH TIME ZONE,
  created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  version       BIGINT       NOT NULL
);
CREATE INDEX ix_monitor_item_tenant ON monitor_item (tenant);

-- Runs, with each recipient's outcome as JSON. Only the latest 100 per item are kept.
CREATE TABLE monitor_run (
  id          VARCHAR(40)  PRIMARY KEY,
  item_id     VARCHAR(40)  NOT NULL,
  fired_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  manual      BOOLEAN      NOT NULL,
  status      VARCHAR(16)  NOT NULL,
  summary     VARCHAR(400) NOT NULL,
  detail      TEXT         NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_monitor_run_item ON monitor_run (item_id, created_at);

-- Inbox. A second message with the same dedup key for the same user is not stored.
CREATE TABLE inbox_message (
  id          VARCHAR(40)  PRIMARY KEY,
  tenant      VARCHAR(64)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  kind        VARCHAR(16)  NOT NULL,
  item_id     VARCHAR(40),
  dedup_key   VARCHAR(200) NOT NULL,
  title       VARCHAR(200) NOT NULL,
  body        TEXT         NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  read_at     TIMESTAMP WITH TIME ZONE,
  CONSTRAINT uq_inbox_dedup UNIQUE (tenant, user_id, dedup_key)
);
CREATE INDEX ix_inbox_user ON inbox_message (tenant, user_id, created_at);
