CREATE TABLE pending_analysis (
 id VARCHAR(64) PRIMARY KEY,
 session_id VARCHAR(40) NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
 payload TEXT NOT NULL,
 claimed BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX ix_analysis_session ON pending_analysis(session_id);
ALTER TABLE file_source ADD COLUMN revision BIGINT NOT NULL DEFAULT 1;
CREATE TABLE report_review (
 id VARCHAR(64) PRIMARY KEY,
 plan_id VARCHAR(40) NOT NULL REFERENCES report_plan(id) ON DELETE CASCADE,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 payload TEXT NOT NULL,
 state VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 reviewer VARCHAR(128),
 decision_at TIMESTAMP WITH TIME ZONE,
 note VARCHAR(500)
);
CREATE INDEX ix_report_review ON report_review(plan_id, state);
