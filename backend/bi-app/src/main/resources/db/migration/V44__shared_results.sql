-- Shared query results for cross-instance download, CSV export and evidence lookup.
CREATE TABLE shared_result (
  result_id  VARCHAR(80) PRIMARY KEY,
  owner_id   VARCHAR(128) NOT NULL,
  tenant     VARCHAR(64) NOT NULL,
  payload    TEXT NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_shared_result_expires ON shared_result (expires_at);
