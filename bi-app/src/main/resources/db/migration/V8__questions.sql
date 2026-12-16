-- Questions a user keeps to ask again: the words only, answered afresh each time.
CREATE TABLE saved_question (
  id         VARCHAR(40)  PRIMARY KEY,
  tenant     VARCHAR(64)  NOT NULL,
  owner      VARCHAR(64)  NOT NULL,
  question   VARCHAR(200) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT saved_question_once UNIQUE (tenant, owner, question)
);

-- One rating per answer, changeable; kept 180 days.
CREATE TABLE answer_feedback (
  session_id VARCHAR(40)   NOT NULL,
  seq        BIGINT        NOT NULL,
  tenant     VARCHAR(64)   NOT NULL,
  owner      VARCHAR(64)   NOT NULL,
  question   VARCHAR(2000) NOT NULL,
  standalone VARCHAR(500)  NOT NULL,
  understood VARCHAR(2000) NOT NULL,
  rating     VARCHAR(8)    NOT NULL,
  reason     VARCHAR(16),
  comment    VARCHAR(500),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (session_id, seq)
);
CREATE INDEX answer_feedback_recent ON answer_feedback (tenant, rating, updated_at);
