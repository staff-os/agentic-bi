-- 对话中的对象问数独立放量，历史设置保持关闭。
ALTER TABLE query_pilot_revision ADD COLUMN business_chat_mode VARCHAR(12) NOT NULL DEFAULT 'OFF';
ALTER TABLE ontology_task ADD COLUMN entry_source VARCHAR(16) NOT NULL DEFAULT 'FORM';
