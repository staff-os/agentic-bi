# 多语言问数阶段 0、1 · 基线和规则 IR 对照

新一轮支持显式相除、排除单一成员、时间分组与比较，新增 `nlu-bindings.tsv` 对照实际绑定。本文保留早期结果，后续见 [P0 实施与复验](nlq-p0-delivery.md)。

[整体设计](multilingual-nlu-ir.md) · [现行问数评测](question-evaluation.md) · [分流](dialogue-routing.md) · [业务准入](w77-evaluation-gates.md)

本阶段只做工程验证。用户发起问数仍走现有解析器。新增适配器的调用方是测试代码，没有修改会话事件、接口、权限、SQL 或运行配置。部署端无需模型、下载或数据迁移。英文和中英混合示例通过的是**离线结构对照**，不能据此宣布已支持线上英文问数。

## 阶段 0 · 固定改动前的行为

以 `361d043c` 为生产代码基线。先运行原有 `QuestionEvaluationTest`，再仅增加逐题摘要导出重跑同一规则用例。后续比较需保持题集、评分器、时钟、租户、目录、词义设置和线程数一致。标准评测使用演示 H2 库、业务日期 2026-12-15、规则模式和本地 4 个工作线程。计时与会话清理完毕后，`rules.tsv` 记录题号、最终回复类型、判定和本次 `query` 的 SHA-256。它检测查询结构变化，不检验 SQL 全部结果、澄清文案或候选顺序。完整评分和候选检查仍由原评测负责。

[QuestionRouteBaselineTest](../../backend/bi-agent/src/test/java/io/staffos/agent/QuestionRouteBaselineTest.java) 独立统计单表与普通解析、业务数据源申请、结果质量核对及事件。一次申请不是一条 SQL。质量核对覆盖缓存命中，用于避免把“未再次访问数据库”误当作“没有交付数据”。

| 路径 | 要保持的行为 |
| --- | --- |
| 先成功查数再咨询、拒绝执行、聊天或求助 | 后续不增加解析、数据源访问或结果交付，单次结束 |
| 口径解释和查询混合，重复发问 | 每轮先解释再出数，只结束一次。缓存复用时仍核对交付 |
| 限定单表，单表解析命中或未命中 | 命中不重复走普通解析，未命中才回退，均只交付一次 |
| 目标入口已接管 | 不再分派普通问数。探针使用本地目标响应替身，真实能力另由目标专项回归 |
| 投影追问和未知分组 | 复用可验证的原查询，未知条件在执行前停止 |

独立多语言材料与原有 428 题分开。仓库外冻结 3 个合成业务域，120 组中英等价对、60 条独立英语表达、60 条混合表达、60 组正反例、30 段五轮旅程，共 330 组、630 次输入。另有 24 条意图探针。606 个参考查询在隔离 SQLite 与独立 Python 重算之间核对，另有 24 次禁止执行。英语为合成表达，未经母语者和业务方签收。此处仅核对参考材料，保留给后续独立首测，不把参考答案自检记作产品成绩。

## 阶段 1 · 原句侧与查询侧独立比较

| 组件 | 已实现的范围 |
| --- | --- |
| [NormalizedText](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/NormalizedText.java) | 折叠连续空白和全角 ASCII，位置映回原句 UTF-16 半开区间，拒绝越界和拆开代理对 |
| [ParsedRequest](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/ParsedRequest.java) | `nlu/v1` 的首问子集。携带租户、授权指纹、目录版本、限定数据集和业务日期。类型化要求记录原片段、指标及口径键、分组词和维度、时间、等值条件。保留未解释区间与原因 |
| [RuleEvidence](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RuleEvidence.java) | 只读原文与目录。复用 `SemanticSearch.mentions/queryable` 和 `TimePhrases`，补充有限英语时间与分组标记。按业务目录别名识别 `region`，不在产品初始化里增加映射 |
| [BoundRequest](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/BoundRequest.java) | 要求唯一指标、唯一时间、最多一个分组及无歧义的等值条件。生成独立的对照结构，未解决的要求不得被忽略 |
| [PlanVerifier](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/PlanVerifier.java) | 逐项比较协议版本、显式数据集、指标、维度、时间、筛选树、汇总门槛、派生列、排序、上限及选项。只允许等价地交换同层 AND 的叶子 |
| [NluAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/NluAudit.java) | 规则评测完成后才读取实际回复中的查询。只写题号、状态、固定差异码，不执行对照查询，不修改原判定 |

每个绑定的原文位置直接嵌入对应要求。原句不从 SemQ 或上一轮的 `QuestionFrame` 反推。首期不处理跨轮继承、动态成员取值、按组排名、复杂运算或完整否定作用域。目录中的成员命中只能用于结构诊断，不等价于业务行授权。任何对照结果都不能作为可执行计划或自动选表证据。

## 如何复现

在仓库根目录用 PowerShell 执行。基线与候选各自都要有摘要导出逻辑。比较旧提交时只移植 `rules.tsv` 导出到隔离工作树，不把候选解析器移过去。先把原始报告、提交与题集摘要存到仓库外。下面的临时目录适合本地重复对照。

```powershell
$evidence = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ("bi-nlu-" + [guid]::NewGuid()))
$reports = 'backend/bi-app/target/question-eval'
Push-Location backend
.\mvnw.cmd -B -ntp -pl bi-app -am test "-Dtest=QuestionEvaluationTest#rulesKeepWhatTheyGetRight" "-Dsurefire.failIfNoSpecifiedTests=false"
Pop-Location
if ($LASTEXITCODE -ne 0) { throw '基线执行失败' }
Copy-Item "$reports/rules.tsv" "$evidence/before.tsv"

# 候选工作树使用相同的业务数据与设置。加上离线对照开关。
Push-Location backend
.\mvnw.cmd -B -ntp -pl bi-app -am test "-Dtest=QuestionRouteBaselineTest,PlanVerifierTest,QuestionEvaluationTest" "-Dbi.eval.nlu=true" "-Dsurefire.failIfNoSpecifiedTests=false"
Pop-Location
if ($LASTEXITCODE -ne 0) { throw '候选执行失败' }
node --test scripts/compare-question-baseline.test.mjs
node scripts/compare-question-baseline.mjs "$evidence/before.tsv" "$reports/rules.tsv"
if ($LASTEXITCODE -ne 0) { throw '存在逐题差异或报告无效' }
Import-Csv "$reports/nlu.tsv" -Delimiter "`t" | Group-Object status | Select-Object Name,Count
```

未传 `-Dbi.eval.nlu=true` 时不会运行适配器。使用全新输出目录或检查文件修改时间，不得把上轮的 `nlu.tsv` 当成本轮报告。逐题工具拒绝重复、缺失或更换题号。任何评分、回复类型或查询摘要变化都会返回非零状态，需逐题复核。不能只看平均正确率。

## 读懂两份报告

- `rules.tsv` 比较改动前后用户路径是否变化。原本答对变成澄清、新增错查、原本未通过变成通过均分开记录。
- `nlu.tsv` 比较两种结构。`NO_PLAN` 是非回答，`OUT_OF_SCOPE` 是多轮、特殊模型或日历场景，`UNRESOLVED` 是证据不足或未覆盖。`MATCH` 与 `DIFFERENT` 只表示可比较的结构是否一致。跳过与未覆盖不计为通过。出现差异先查看原要求、原评分与编译绑定，不自动修改原答案。
- 运行时观察、业务范围扩大和自动执行均留到后续阶段。停用离线检查只需省略测试属性。保留冻结题、首测与复测各自的摘要，禁止用验收原句优化规则。

## 本轮验证结果

原始规则基线和开启离线对照后的统一回归均为 426/428 正确、0/428 错误执行。两道原有候选未进前三的问题仍在，未修改题集、已知问题标注或评分规则。租户开启现有业务词义后的 428/428 属于另一套配置，不能归为新 IR 的提升。业务词义正反例专项中，组合召回开发组原有的 1 次违反标注执行仍在，该专项与统一题集分开计分。

| 离线对照状态 | 数量 | 解读 |
| --- | ---: | --- |
| MATCH | 41 | 独立生成的结构与实际查询相同 |
| DIFFERENT | 2 | 一处周粒度与排序表达不同，一处限定数据集在实际查询中未显式写出。保留差异供复核 |
| UNRESOLVED | 164 | 当前首问适配器无法证明全部条件 |
| OUT_OF_SCOPE | 48 | 多轮、特殊模型或日历等暂不处理 |
| NO_PLAN | 173 | 没有可比较的回答查询 |

这里仅有 43 条产生了可比较的两份结构。两处差异均未改变用户实际执行的查询。后续要在绑定层验证隐式数据集与显式限定是否等价，并检查时间粒度对结果列和排序的影响。完成验证前，不能把它们直接改判为一致。
