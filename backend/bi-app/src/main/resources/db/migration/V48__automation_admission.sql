-- 系统的选择与用户后来指定的数据是否一致。为空表示没有可比较的后续选择。不保存问句和数据集名称。
ALTER TABLE dataset_choice_decision ADD COLUMN agreed BOOLEAN;

-- 自动分析的结论类别，以及收件人的评价。
ALTER TABLE alert_analysis ADD COLUMN verdict VARCHAR(12);
ALTER TABLE alert_analysis ADD COLUMN rating VARCHAR(12);
ALTER TABLE alert_analysis ADD COLUMN rated_at TIMESTAMP WITH TIME ZONE;
CREATE INDEX ix_alert_analysis_period ON alert_analysis (tenant, created_at);

-- 自动化能力的开启、停用和退回记录，按租户追加。同一版本的并发修改只有一次成功。evidence 只存数量。
CREATE TABLE automation_admission (
  tenant VARCHAR(64) NOT NULL,
  capability VARCHAR(32) NOT NULL,
  revision BIGINT NOT NULL,
  action VARCHAR(16) NOT NULL,
  evidence TEXT NOT NULL,
  actor VARCHAR(128) NOT NULL,
  changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, capability, revision)
);

-- 验证成绩的汇总数字。同一套材料只接受首次成绩，不保存题目和答案。
CREATE TABLE automation_evaluation (
  tenant VARCHAR(64) NOT NULL,
  kind VARCHAR(24) NOT NULL,
  reference VARCHAR(80) NOT NULL,
  total INTEGER NOT NULL,
  failed INTEGER NOT NULL,
  wrong INTEGER NOT NULL,
  actor VARCHAR(128) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (tenant, kind, reference)
);
