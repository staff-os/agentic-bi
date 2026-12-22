-- What the daily comparison of a published dataset with its data found: columns that changed type
-- and dimension values its list does not know, and which of them a steward chose to ignore.
CREATE TABLE dataset_review (
  dataset      VARCHAR(64) PRIMARY KEY REFERENCES dataset_model (ds_key) ON DELETE CASCADE,
  findings     TEXT        NOT NULL,
  ignored      TEXT        NOT NULL,
  checked_at   TIMESTAMP WITH TIME ZONE,
  attempted_at TIMESTAMP WITH TIME ZONE NOT NULL
);
