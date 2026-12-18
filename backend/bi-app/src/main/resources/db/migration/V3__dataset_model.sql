-- Datasets modeled in the UI: the draft being edited and the version published to the
-- semantic layer, both as JSON in the format of io.staffos.modeling.DatasetSpec.

CREATE TABLE dataset_model (
  ds_key            VARCHAR(40)  PRIMARY KEY,
  tenant            VARCHAR(64)  NOT NULL,
  name              VARCHAR(64)  NOT NULL,
  data_source       VARCHAR(40)  NOT NULL,
  draft             TEXT         NOT NULL,
  published         TEXT,
  published_version INT          NOT NULL,
  published_at      TIMESTAMP WITH TIME ZONE,
  published_by      VARCHAR(128),
  status            VARCHAR(16)  NOT NULL,
  last_error        VARCHAR(2000),
  created_by        VARCHAR(128) NOT NULL,
  created_at        TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_by        VARCHAR(128) NOT NULL,
  updated_at        TIMESTAMP WITH TIME ZONE NOT NULL,
  version           BIGINT       NOT NULL
);
CREATE INDEX ix_dataset_model_tenant ON dataset_model (tenant);
CREATE INDEX ix_dataset_model_source ON dataset_model (data_source);
