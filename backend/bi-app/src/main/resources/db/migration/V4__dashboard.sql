-- Dashboards: the owner's draft and the version viewers see, both as JSON in the format of
-- io.staffos.dashboard.DashboardSpec. Widgets hold semantic queries, never data.

CREATE TABLE dashboard (
  id                VARCHAR(40)  PRIMARY KEY,
  tenant            VARCHAR(64)  NOT NULL,
  owner             VARCHAR(128) NOT NULL,
  title             VARCHAR(64)  NOT NULL,
  visibility        VARCHAR(16)  NOT NULL,
  draft             TEXT         NOT NULL,
  published         TEXT,
  published_version INT          NOT NULL,
  published_at      TIMESTAMP WITH TIME ZONE,
  published_by      VARCHAR(128),
  status            VARCHAR(16)  NOT NULL,
  created_at        TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_by        VARCHAR(128) NOT NULL,
  updated_at        TIMESTAMP WITH TIME ZONE NOT NULL,
  version           BIGINT       NOT NULL
);
CREATE INDEX ix_dashboard_tenant ON dashboard (tenant);
