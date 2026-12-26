-- 用户操作的短期预检引用。删除会话时连同引用一起回收，不复制查询和条件。
CREATE TABLE IF NOT EXISTS answer_reuse (
 tenant VARCHAR(64) NOT NULL,
 owner VARCHAR(128) NOT NULL,
 id VARCHAR(40) NOT NULL,
 session_id VARCHAR(40) NOT NULL,
 event_seq BIGINT NOT NULL,
 candidate_digest VARCHAR(64) NOT NULL,
 binding_digest VARCHAR(64) NOT NULL,
 expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
 saved_id VARCHAR(40),
 name_digest VARCHAR(64),
 PRIMARY KEY (tenant,owner,id),
 FOREIGN KEY (session_id,event_seq) REFERENCES session_event(session_id,seq) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS answer_reuse_expiry ON answer_reuse(expires_at);
