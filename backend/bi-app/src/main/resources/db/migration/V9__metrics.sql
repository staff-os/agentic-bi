-- Metric management. The semantic model is shared by all tenants, so these are keyed by metric.

-- Composite metrics created in the platform; they join the semantic layer once approved.
CREATE TABLE metric_definition (
  metric_key  VARCHAR(64)  PRIMARY KEY,
  name        VARCHAR(100) NOT NULL,
  synonyms    TEXT         NOT NULL,
  description VARCHAR(500) NOT NULL,
  domain      VARCHAR(64)  NOT NULL,
  unit        VARCHAR(32)  NOT NULL,
  format      VARCHAR(16)  NOT NULL,
  polarity    VARCHAR(16)  NOT NULL,
  owner       VARCHAR(128) NOT NULL,
  active      BOOLEAN      NOT NULL,
  created_by  VARCHAR(128) NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Caliber versions proposed in the platform, from draft to approval.
CREATE TABLE metric_caliber_change (
  caliber_id     VARCHAR(80)  PRIMARY KEY,
  metric_key     VARCHAR(64)  NOT NULL,
  version        INT          NOT NULL,
  dataset        VARCHAR(64)  NOT NULL,
  definition     TEXT         NOT NULL,
  reason         VARCHAR(500) NOT NULL,
  status         VARCHAR(16)  NOT NULL,
  proposed_by    VARCHAR(128) NOT NULL,
  proposed_at    TIMESTAMP WITH TIME ZONE NOT NULL,
  submitted_at   TIMESTAMP WITH TIME ZONE,
  reviewed_by    VARCHAR(128),
  reviewed_at    TIMESTAMP WITH TIME ZONE,
  review_comment VARCHAR(500),
  replay         TEXT,
  updated_at     TIMESTAMP WITH TIME ZONE NOT NULL,
  UNIQUE (metric_key, version)
);

-- Which version is each metric's current caliber, written by approvals and rollbacks.
CREATE TABLE metric_default (
  metric_key VARCHAR(64)  PRIMARY KEY,
  caliber_id VARCHAR(80)  NOT NULL,
  changed_by VARCHAR(128) NOT NULL,
  changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
  reason     VARCHAR(500)
);
