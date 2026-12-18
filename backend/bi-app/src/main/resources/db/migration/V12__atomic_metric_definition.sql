-- Allow platform-created metric definitions in metric management to be either atomic or composite.
ALTER TABLE metric_definition
  ADD COLUMN metric_type VARCHAR(16) NOT NULL DEFAULT 'COMPOSITE';
