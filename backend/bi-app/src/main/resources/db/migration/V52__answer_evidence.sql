-- 只保存证据的父记录与时间。授权后从原事件读取口径和原条件，不再次复制取值。
CREATE TABLE answer_evidence (
 tenant VARCHAR(64) NOT NULL,
 id VARCHAR(40) NOT NULL,
 owner VARCHAR(128) NOT NULL,
 parent_id VARCHAR(40) NOT NULL,
 event_seq BIGINT NOT NULL,
 parent_kind VARCHAR(16) NOT NULL,
 executed_at TIMESTAMP WITH TIME ZONE,
 served_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (tenant,id),
 UNIQUE (tenant,parent_id,event_seq,owner),
 FOREIGN KEY (parent_id,event_seq) REFERENCES session_event(session_id,seq) ON DELETE CASCADE
);
CREATE INDEX evidence_parent ON answer_evidence (parent_id,event_seq);
