-- Settlement cards: changes to the semantic layer proposed in conversations. open_key repeats the
-- fingerprint while a card waits for a decision, so the same change has one open card at most.
CREATE TABLE semantic_proposal (
  id           VARCHAR(40)  PRIMARY KEY,
  tenant       VARCHAR(64)  NOT NULL,
  type         VARCHAR(32)  NOT NULL,
  title        VARCHAR(500) NOT NULL,
  payload      TEXT         NOT NULL,
  fingerprint  VARCHAR(64)  NOT NULL,
  open_key     VARCHAR(64),
  status       VARCHAR(16)  NOT NULL,
  caliber      VARCHAR(80),
  check_result TEXT,
  proposed_by  VARCHAR(128) NOT NULL,
  reviewed_by  VARCHAR(128),
  review_note  VARCHAR(500),
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT semantic_proposal_open UNIQUE (tenant, open_key)
);
CREATE INDEX semantic_proposal_queue ON semantic_proposal (tenant, updated_at);
CREATE INDEX semantic_proposal_same ON semantic_proposal (tenant, fingerprint, created_at);

-- Who said it, once per conversation. Deleting a conversation deletes its words here too.
CREATE TABLE semantic_proposal_source (
  proposal_id VARCHAR(40)   NOT NULL REFERENCES semantic_proposal (id) ON DELETE CASCADE,
  session_id  VARCHAR(40)   NOT NULL REFERENCES chat_session (id) ON DELETE CASCADE,
  user_id     VARCHAR(128)  NOT NULL,
  words       VARCHAR(2000) NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (proposal_id, session_id)
);
CREATE INDEX semantic_proposal_source_session ON semantic_proposal_source (session_id);

-- The semantic model an answer was computed with, to tell complaints before a change from those
-- after it. Null for ratings given before this column existed.
ALTER TABLE answer_feedback ADD COLUMN model_version BIGINT;

-- Joined tables of a published dataset whose keys are no longer unique, one join per line.
CREATE TABLE dataset_join_key (
  dataset      VARCHAR(64) PRIMARY KEY,
  repeated     TEXT        NOT NULL,
  checked_at   TIMESTAMP WITH TIME ZONE,
  attempted_at TIMESTAMP WITH TIME ZONE NOT NULL
);
