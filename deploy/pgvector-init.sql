-- 在已安装 pgvector 的 BI 元数据库中执行。应用启动不自动申请扩展权限。
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE IF NOT EXISTS bi_metric_vectors (
 namespace VARCHAR(64) NOT NULL,
 metric VARCHAR(128) NOT NULL,
 embedding vector NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(namespace,metric)
);
