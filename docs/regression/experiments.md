# 多语言实验与盲测

语义 IR 离线对照、意图分类实验、蒸馏和真实业务盲测。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 规则证据与语义 IR

修改多语言规则证据或语义 IR 时，回归 QuestionRouteBaselineTest、PlanVerifierTest、QuestionEvaluationTest，分别检查默认路径和 `-Dbi.eval.nlu=true` 的离线报告。按[基线和规则 IR 对照](../design/multilingual-nlu-baseline.md)比较逐题摘要，禁止以候选查询反推原文要求。独立验收题和逐题成绩保留在仓库外。

## 多语言意图分流

修改[多语言意图分流](../design/multilingual-intent.md)时另跑 IntentPilotTest、LocalIntentModelTest、NluConfigurationTest、DialogueTest、ProjectionTurnTest、ChoiceReplayTest、AgentApiTest、@dialogue、@models 与 @question-conflict。分别核对关闭、影子和隔离建议模式。不要用分类标签授权执行，影子任务不得读业务行或写会话。训练语料、开发校准和独立验收必须分开。不要提交权重、验收问句或逐题成绩。

## 阶段 2.1 离线实验

修改 [阶段 2.1 离线实验](../design/multilingual-intent-21.md)时执行 `python -B -m unittest discover -s scripts/nlu/experiments`。预先锁定候选，封存预测后再联表评分。拒判保留在宏 F1 分母，独立首测和去重后的历史复测分开报告。

## 阶段 2.2 E5 实验

修改[阶段 2.2 E5 实验](../design/multilingual-intent-22.md)时另跑 `python -B -m unittest discover -s scripts/nlu/e5`。按[运行说明](../../scripts/nlu/e5/README.md)核对训练包摘要、跨设备开发集一致性、两次预测的共同分母、高分误判和固定覆盖率。拒判不算作正确，零接纳不能作为零风险的证明。

## 魔搭迁移实验

修改[魔搭迁移实验](../design/multilingual-modelscope.md)时运行 `python -B -m unittest discover -s scripts/nlu/modelscope`，按[复现说明](../../scripts/nlu/modelscope/README.md)核对快照摘要和开发集表示。外部数据只读许可范围内的训练分片，禁止执行来源 SQL。按同一题号集合对照加入公开语料前后结果，开发集预选和事后分析分开记录。

## E5-base 跨行业实验

修改 [E5-base 中文保持与跨行业实验](../design/e5-base-transfer.md)时运行 `python -B -m unittest discover -s scripts/nlu/transfer`。按[实验说明](../../scripts/nlu/transfer/README.md)先封存所有批次预测，再关联金标。复核每批语言、行业、动作和非动作覆盖，防止重复归一化造成全部拒判。历史题不得用于蒸馏、采样或校准。

## E5-base 蒸馏

修改 [E5-base 蒸馏](../design/e5-base-distillation.md)时另跑 `python -B -m unittest discover -s scripts/nlu/distill` 和 `python -B -m unittest discover -s scripts/nlu/distill/tools`。按[复验步骤](../../scripts/nlu/distill/README.md)分开记录预选首测、追加复核和独立新题。核对原始高分错误、接纳错误、覆盖率和历史逐题回退。复核不得改写首选或重新接纳拒判。计时须在相同输入上轮换顺序，核对单条与批量结果。

## 盲测定时复跑

并列排序回归须覆盖升降序、明确次排序、重复行、跨段错序、错数及舍入后才相等的值。先在同一份历史原始输出上比较新旧判分，再用相同封存材料实跑。定时任务的两组必须核对同一个提交，组间出现版本覆盖时停止。

修改 `scripts/p4/rerun.py` 时运行 `python -B -m unittest discover -s scripts/p4`，并在测试机用一份封存材料实跑，确认结束后没有遗留 `bi-blind-rerun-` 容器和网络。材料、答案或出题日期与封存摘要不一致时必须中止。判分沿用 `validation.judge`，不得为复跑另设更宽的标准。报告只能写成复测，不得出现问句和数字。

结果契约专项须用业务真值核对列、单位、实际数据血缘和已标注查询条件。用错数字、同值错单位、额外来源、漏筛选和截断做反例。严格验收必须逐轮通过，失败报告不得成为后续比较基线。

定时双组回归在 Linux 核对 `scheduled.py`，覆盖旧题跳过或失败后仍跑严格组、缺少部署记录、复跑期间切版、出题日期或题库变化。用仓库外同一份封存材料核对首轮及复测。核对任务退出码并确认容器与网络已回收。

## 真实业务盲测

修改盲测评分、运行脚本或出题模板（`scripts/p4`）时，运行 `python -B -m unittest discover -s scripts/p4` 和 `scripts/p4/tableqa`。数字不对必须记为错误执行，拿不准的记为待复核，不得计为正确。题目、答案和成绩不得入库。见[真实业务盲测](../design/business-blind-validation.md)。
