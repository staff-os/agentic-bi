CREATE TABLE analysis_run (
  id VARCHAR(64) PRIMARY KEY,
  session_id VARCHAR(40) NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
  payload TEXT NOT NULL,
  state VARCHAR(16) NOT NULL
);
CREATE INDEX ix_analysis_run_session ON analysis_run(session_id);
