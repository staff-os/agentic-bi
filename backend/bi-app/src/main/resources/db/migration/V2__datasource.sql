-- Data sources users connect, and the tables read from them by metadata sync.

CREATE TABLE data_source (
  ds_key       VARCHAR(40)  PRIMARY KEY,
  tenant       VARCHAR(64)  NOT NULL,
  name         VARCHAR(64)  NOT NULL,
  description  VARCHAR(500),
  type         VARCHAR(32)  NOT NULL,
  settings     TEXT         NOT NULL,
  -- AES-GCM ciphertext; the key is configured outside the database.
  secret       TEXT,
  built_in     BOOLEAN      NOT NULL,
  status       VARCHAR(16)  NOT NULL,
  last_test    TEXT,
  last_sync    TEXT,
  created_by   VARCHAR(128) NOT NULL,
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_by   VARCHAR(128) NOT NULL,
  updated_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  version      BIGINT       NOT NULL
);
CREATE INDEX ix_data_source_tenant ON data_source (tenant);

CREATE TABLE data_source_table (
  ds_key       VARCHAR(40)  NOT NULL REFERENCES data_source (ds_key) ON DELETE CASCADE,
  schema_name  VARCHAR(128) NOT NULL,
  table_name   VARCHAR(256) NOT NULL,
  table_type   VARCHAR(16)  NOT NULL,
  remarks      VARCHAR(1000),
  columns      TEXT         NOT NULL,
  PRIMARY KEY (ds_key, schema_name, table_name)
);

CREATE INDEX ix_audit_target ON audit_log (tenant, target, id);
