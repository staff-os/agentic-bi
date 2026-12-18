-- Data freshness: what the probes found per published dataset. The semantic model is shared by all
-- tenants, so the state is keyed by dataset only.
CREATE TABLE dataset_freshness (
  dataset      VARCHAR(64)  PRIMARY KEY,
  data_source  VARCHAR(64)  NOT NULL,
  latest       DATE,
  checked_at   TIMESTAMP WITH TIME ZONE,
  changed_at   TIMESTAMP WITH TIME ZONE,
  notified_at  TIMESTAMP WITH TIME ZONE,
  failures     INT          NOT NULL,
  error        VARCHAR(500),
  attempted_at TIMESTAMP WITH TIME ZONE
);

-- Bumped when a data source's data changes; part of every result-cache key.
CREATE TABLE data_version (
  data_source VARCHAR(64) PRIMARY KEY,
  version     BIGINT      NOT NULL
);

-- Daily metadata sync of a data source.
CREATE TABLE datasource_sync_schedule (
  tenant       VARCHAR(64)  NOT NULL,
  data_source  VARCHAR(64)  NOT NULL,
  enabled      BOOLEAN      NOT NULL,
  at_time      VARCHAR(5)   NOT NULL,
  last_run     TIMESTAMP WITH TIME ZONE,
  last_result  VARCHAR(400),
  last_ok      BOOLEAN      NOT NULL,
  updated_by   VARCHAR(128) NOT NULL,
  updated_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, data_source)
);

-- One structure-change notice per dataset per day.
CREATE TABLE freshness_notice (
  tenant     VARCHAR(64) NOT NULL,
  dataset    VARCHAR(64) NOT NULL,
  notice_day DATE        NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, dataset, notice_day)
);
