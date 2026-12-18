-- Saved self-service analyses. The layout (what was picked) is saved, never the result: opening
-- an analysis runs it again under the viewer's permissions.
CREATE TABLE saved_analysis (
  id          VARCHAR(40)   PRIMARY KEY,
  tenant      VARCHAR(64)   NOT NULL,
  owner       VARCHAR(128)  NOT NULL,
  title       VARCHAR(120)  NOT NULL,
  description VARCHAR(1000) NOT NULL,
  layout      TEXT          NOT NULL,
  shared      BOOLEAN       NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT saved_analysis_title UNIQUE (tenant, owner, title)
);

CREATE INDEX saved_analysis_tenant ON saved_analysis (tenant, updated_at);
