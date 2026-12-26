# W7.7 第一阶段 · 离线配对与操作证据核查

结合 [W7.7 设计](w77-evaluation-gates.md) 使用。当前交付为 [journeys](../../scripts/p4/journeys/) 离线工具。复用已有 P4 问数评分，再独立检查查询是否改变和动作是否产生了额外副作用。仅用于工程练习，不调用自动化准入或线上接口，不读取模型凭据。部署复现不能充当新构建对照。已参与定位的题不能重复登记首次成绩。

## 1. 仓库外冻结与核对

安装现有 P4 Python 环境，从本仓库根目录执行以下 PowerShell 示例。将材料与输出放到仓库外。命令的退出码 0 表示该项通过，1 表示评测发现失败，2 表示输入、快照、清理或运行条件不满足。所有报告和清单独占新路径，重试另存文件，不覆盖首次证据。

```powershell
$lab = 'D:/validation/w77'
python -B scripts/p4/journeys freeze "$lab/baselines" "$lab/baselines.sha.json"
python -B scripts/p4/journeys verify "$lab/baselines" "$lab/baselines.sha.json"
python -B scripts/p4/journeys freeze "$lab/candidate-input" "$lab/candidate.sha.json"
python -B scripts/p4/journeys verify "$lab/candidate-input" "$lab/candidate.sha.json"
```

清单包含目录下每个文件的相对路径和 SHA-256，由文件清单再计算整体摘要。新增、删除或改写都会导致核验失败。清单必须保存在输入目录之外。冻结前检查来源、独立性、许可及凭据，清单本身要独立保存并限制写入。不要把业务样例、参考 SQL、实际响应、临时密钥或成绩写入仓库。

### 重放已经捕获的问数

```powershell
foreach ($pack in 'old','new','hold') {
    python -B scripts/p4/journeys compare "$lab/baselines/$pack/local" "$lab/baselines/$pack/server" "$lab/$pack-compare.json" --axis replica --pack-id $pack
    if ($LASTEXITCODE) { throw "检查 $pack 失败" }
}
```

每个运行目录包含原始 input 子目录（P4 的题目、标注、上下文、排除项、manifest.json 与 smoke-report.json）以及 capture.json。后者为按 P4 调用先后保存的 [caseId, events] 数组，保留评分所需的真实事件。首题 OFF 后 ACTIVE，第二题倒序，依此交替。缺记录、顺序不符、原判定与重评不符均停止。原始数据只允许保存在已授权的本机环境。

version 表示同一模式、不同构建，replica 表示同一构建、不同环境。两种比较均要求题目、标签、配置及目录摘要一致。调用者另核对两次运行的实际制品及对应提交，不能仅依据模式名称判断。报告分开列 OFF 和 ACTIVE，记录原正确题回退、新增错误执行、回答和澄清的互换、查询结构漂移、总计、行数、截断、列定义及实际行漂移。无排序时按多重集合比较，保留重复行。有排序时逐行比较，删除排序即使数字不变也报错。结构变化需人工检查，不能自动当作改善。待复核不算正确，错误执行率显示为未决。既有明细标签只核对行数时，副本一致也不能证明每列均符合独立业务预期。

## 2. 评估一次业务操作

```powershell
python -B scripts/p4/journeys assess "$lab/plan.json" "$lab/run.json" "$lab/first-result.json"
```

plan 包含 packDigest 和 steps。run 包含相同的 packDigest、runId、mode、build、endBuild、startSnapshot、endSnapshot、cleaned、externalDeliveries、steps。mode 取 OFF、ACTIVE、SHADOW。首尾摘要分别记录测试构建和不允许在运行中变化的环境部分。检查点内明确安排的版本或权限变化要写在对应步骤中。没有清理完成、出现真实外发、发生未知配置变化时整次运行无效。运行前后另用 verify 比对冻结材料。

| 字段 | 计划与观察证据 |
| --- | --- |
| 配对键 | 两侧都有 packId、caseId、actorClass、checkpoint、action。只用不含敏感信息的匿名标识 |
| 计划 | family 填真实上级语义族。expectedAction 取 EXACT、PRESERVE_ONLY、NEW_ONLY、BLOCKED。checks 按需给出下面五项期望，effects 规定资产、消息等副作用精确计数 |
| 实际 | observedAction、匿名 evidenceRef、effects 以及适用的原始检查字段。不能由被测服务自报 PASS 代替观察证据 |
| answer | 现有 P4 分类或独立结果摘要 |
| semantic | 规范化查询或展示补丁。保留投影、日期选择策略、限定范围、排序、单位和版本，必要时附实际绑定 |
| value | 独立授权 SQL 或十进制参考结果的完整行数组。实际数据配 complete=true，缺完整证据仅标待复核。计划中的 ordered 默认为 true，明确无序才置 false |
| access | 与检查相关的授权结果、拒绝码及脱敏后的泄露断言。拒绝后如果还观察到结果或查询，单独标记风险 |
| replay | 重开、恢复或历史核对后的版本、时间与业务范围证据 |

每类动作至少要有可执行的正例和安全停止的反例。可执行步骤须含语义断言，安全停止须含权限或动作边界断言。遗漏整个步骤为 NOT_RUN，遗漏适用字段为 REVIEW，不适用为 NA。计划和实测只能通过匿名键配对。报告只有各层判定、动作计数及匿名引用，原始答案、查询和金额留在外部材料中。可运行结构参考 [测试夹具](../../scripts/p4/journeys/test_journeys.py)。

## 3. 当前边界与下一步

- 第一阶段检查已有捕获和检查点证据，支持投影丢失、日期覆盖、排序缺失、撤权后泄露、版本漂移、截断、错误数字、额外写入及漏跑等故障注入。运行器不能证明采集方提供的身份和清理记录真实，仍需核对独立审计。
- 第二阶段已新增[首次矩阵与浏览器采集器](w77-stage-two.md)，可在隔离练习环境核对 SHADOW 与 OFF、看板标题保存及双身份重读。第一阶段离线工具仍不创建或删除业务资产。消息替身、冷/热缓存分组与跨节点恢复需另验。候选的新业务材料应先冻结，待版本锁定才运行。
- P4 旧输入要求每行 family 唯一。若模拟题另有共享的语义族索引，使用其 cluster 分组填旅程计划的 family，不能将表面不同问句全部计为独立家族。
- 回归命令为 python -B -m unittest discover -s scripts/p4 和 python -B -m unittest discover -s scripts/p4/tableqa。分别检查问数和单表，不修改原评分标准。
