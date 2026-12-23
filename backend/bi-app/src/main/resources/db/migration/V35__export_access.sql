-- 导出权限。没有记录时能看到数据的人都可以导出，与升级前一致。各数据集的最高可导出密级保存在 perm_dataset_policy。
CREATE TABLE perm_export (
  tenant      VARCHAR(64)  PRIMARY KEY,
  restricted  BOOLEAN      NOT NULL,
  allowed     TEXT         NOT NULL,
  version     BIGINT       NOT NULL,
  updated_by  VARCHAR(128) NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
