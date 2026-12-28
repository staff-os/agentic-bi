-- 诊断聚合与回补查询索引：消除 session_event、report_outbox、answer_feedback 与 query_ticket 的全表扫描。
CREATE INDEX ix_session_event_op_turn ON session_event(session_id, operation_id, type, seq);
CREATE INDEX ix_session_event_type_diag ON session_event(type, diagnosed_at);
CREATE INDEX ix_answer_feedback_lookup ON answer_feedback(tenant, owner, session_id, rating, seq);
CREATE INDEX ix_outbox_created ON report_outbox(created_at);
CREATE INDEX ix_outbox_pending_state ON report_outbox(state, sent_at, created_at);
CREATE INDEX ix_query_tenant_state_exp ON query_ticket(tenant, state, expires);
