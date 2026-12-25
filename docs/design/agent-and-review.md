# 快慢双路径 Agent 与独立审查实现原理（`bi-agent` & `bi-review`）

本文阐述智析 BI 对话智能体的核心实现原理，涵盖意图分流、规则与大模型混合解析、按需上下文召回、自动选数据集、DAG 并发归因、工具箱、会话事件流以及物理隔离审查模块 `bi-review`。核心代码位于 `backend/bi-agent` 与 `backend/bi-review`。

---

## 1. 快慢双路径架构全景

为兼顾**确定性问数的低延迟/零幻觉**与**复杂异动归因的多步骤深度推理**，`AgentService` 将用户消息分流为三条执行轨道：

```mermaid
flowchart TB
    MSG["用户输入 + Scope + 限定数据集 + 会话模型"] --> ROUTER["IntentRouter 意图分流"]

    ROUTER -->|"寒暄 / 帮助 / 查目录 / 问口径"| DIALOGUE["对话轨道 (Dialogue)<br/>直接返回文字与目录卡片，零查询"]
    ROUTER -->|"查数 / 排名 / 比例 / 对比 / 明细"| FAST["快路径 (NLQ → SemQ)"]
    ROUTER -->|"为什么上涨 / 下降 / 异动归因"| SLOW["慢路径 (DAG 归因规划)"]

    subgraph FAST_BOX["快路径：确定性问数"]
        PARSE["RoutedParser<br/>RuleBasedQuestionParser + LlmQuestionParser"]
        PACK["SemanticQueryContextPacker<br/>五路按需上下文召回"]
        PICK["DatasetPicker / DatasetChoices<br/>自动选数据集 (OFF/SHADOW/ACTIVE)"]
        FRAME["QuestionFrame / TableFollowUp<br/>多轮追问上下文维护"]
        PARSE --- PACK
        PARSE --> PICK --> FRAME
    end

    subgraph SLOW_BOX["慢路径：多步并发归因"]
        PLAN["ReportPlanning / Planner<br/>生成 TaskGraph (DAG)"]
        EXEC["PlanExecutor + ToolBox<br/>并发执行各步工具 (SSE 实时推送)"]
        REV["ReviewAgent (bi-review)<br/>物理隔离数值与日期审查"]
        PLAN --> EXEC --> REV
    end

    FAST --> FAST_BOX --> QS["QueryService (semq/v1)"]
    SLOW --> SLOW_BOX
    EXEC --> QS
    QS --> CHART["ChartAdvisor / AnswerWriter<br/>结论文案 + 图表推荐 + 血缘"]
    REV -->|"PASS / MEDIUM"| REPORT["交付研报与证据"]
    REV -->|"FAIL"| BLOCK["阻断结论并显式告警"]
```

---

## 2. 意图分流与对话轨道（`IntentRouter` & `Dialogue`）

- **`IntentRouter`** 基于技能注册表（`SkillRegistry`）与规则优先判断用户意图：
  - **元数据与对话类**（寒暄、帮助、“有哪些指标/数据集”、“GMV 怎么算”）：进入 `Dialogue`，仅基于当前用户可见语义目录生成回复与交互卡片（指标口径卡、数据集列表卡），**绝不发起数仓查询**。
  - **边界消歧**：当句尾“是什么”与时间、排名、涨跌原因同现（如“上周 GMV 环比下降最多的十个渠道是什么”）时，优先路由至取数或归因，避免误判为口径咨询。
  - **混合请求**：一次提问同时含咨询与取数时单轮完成，仅触发一次 `TURN_DONE`。
- 详见 [问数对话分流](dialogue-routing.md)。

---

## 3. 快路径：混合 NLQ 解析与护栏体系

### 3.1 规则引擎 + 大模型混合路由（`RoutedParser`）

系统支持按会话切换本地规则引擎或外部/本地 OpenAI 兼容大模型（`CompatibleLlmClient` / `SpringAiLlmClient`），并遵循**模型只产 `semq/v1`、确定性校验兜底**的原则：

1. **`RuleBasedQuestionParser`（确定性规则解析器）**：
   - 拆解中文时间短语（`TimePhrases`、`CalendarPhrases`、`HolidayPhrases`）、维度与实体值（`DimensionResolver`、`EntityLookup`、`EntityNames`）、指标与计量词（`MetricRequirements`）、计算与比率（`Calculations`、`Ratio`、`Arithmetic`）、排名与阈值（`Ranking`、`ChangeRank`、`Threshold`）、条件与单条记录（`Conditions`、`RowConditions`、`Compound`）以及未识别残余词检查（`Leftover`、`Unsupported`）。
   - 命中 `Unsupported` 或 `Unclear` 时绝不猜测，直接返回 `ParseOutcome.clarify(...)` 引导用户点选或补充。
2. **`LlmQuestionParser` + `SemanticQueryContextPacker`（按需多路召回）**：
   - 面对大目录与口语化表达，先由 `SemanticQueryContextPacker` 在当前 `Scope` 权限内聚合五路证据：词法命中、`Discovery` 语义推荐、候选指标对齐的数据集维度、同租户 `VerifiedQuery`（严格经 `SemanticModel.verifiedQueries(tenant)` 读取）以及口径场景/单位/过滤条件与非敏感维度值域兜底值提示。
   - 可见指标数 `<= 20` 保留全量，超过 20 按确定性排序裁剪至 Top-15 指标、Top-24 维度、Top-3 已验证示例；密级 `>= 2` 维度绝不输出 `sampleValues`。
   - 模型输出的 `SemanticQuery` 仍须通过 `QueryService.compile`、`preserves()` 与 `rules.stated()` 护栏校验，防止模型幻觉添加无关指标、维度或吞掉过滤条件。
3. **业务词义与图谱辅助**：
   - `HintResolver` 融合词法、本体同义词与可选向量召回（`SemanticHintIndex`），支持租户级影子/生效模式在线切换。
   - `GraphAssist` 在问句仍有未读懂词或存在多个候选指标时，仅做候选**删减**（保留同时满足已知维度/条件的指标），绝不凭空新增或提前执行。

### 3.2 单表问数与自动选数据集

- **限定数据集问数（`TableIntent` / `TableVocabulary` / `TableExecutionCheck` / `TableFollowUp`）**：当用户限定单份数据集（或自动选定唯一数据集）时，支持直接查询业务明细与关联维表属性；仅当 `TableFollowUp` 能完整往返还原所有条件时才保留追问状态。
- **自动选数据集（`DatasetPicker` & `DatasetChoices`）**：当用户未指定数据集且多份数据集含同名指标或模糊实体时，在可见数据集内综合字段、维值、指标、词义与名称打分，仅对 Top-3 试编译；唯一通过且分差足够才自动选用并在回答顶部标注可切换，否则返回候选列表澄清。默认影子模式（`BI_DATASET_CHOICE=SHADOW`），由 `AutomationAdmissions` 按租户核对启用条件并在被多次换掉时自动退回，错误执行率要求为 `0`。

### 3.3 多轮上下文与追问（`QuestionFrame` & `FollowUps`）

- 每次成功解析的聚合查询沉淀为不可变 `QuestionFrame`（记录指标、维度、过滤、时间、对比、计算、排序、行数及 `extra` 扩展条件），支持“再按渠道拆分”“换成上个月”“只看华东”“按变化量排序”等自然追问，保证 `toMap` / `fromQuery` 与前端条件标签完整往返不丢条件。

---

## 4. 慢路径：DAG 归因规划与并发执行

### 4.1 规划生成（`ReportPlanning` & `Planner`）

当用户询问“为什么近 30 天 GMV 下滑了”或“为什么 12 月 1 日到 7 日退款上升”时：

1. **时间范围完整保留**：`ReportPlanning` 将相对周期的 `n` 或具体起止日期写入计划参数，所有工具统一经 `ToolCall.range` 还原时间；相对时间与起止日期互斥，滚动周期缺少 `n` 时直接报错，严禁按 `1` 计算。
2. **动态 DAG 构建**：`Planner` 生成包含节点依赖关系的 `TaskGraph`：
   - 第 1 层：`MetricChangeTool`（总体波动与基线核验）
   - 第 2 层（并发）：多维度 `DrilldownTool`（贡献度拆解，读取全部取值，超过 200 个时不判断谁变化最大）、可加指标 `LayeredDrillTool`（逐层定位，最多 3 层，每层重判显著性，仅定位不做因果断言）、比率/复合指标 `MetricPartsTool`（分子分母构成拆解）、`EventRecallTool`（经 `EventMatcher` 按权限召回同期业务事件，写作「同期发生，待核实」）
   - 第 3 层：`WriteReportTool`（汇总全部工具证据，按 `AnalysisReport` 结构生成带 `Claim`、`Figure` 与 `Evidence` 引用的归因研报）
3. **提前终止与对比基线（`Baseline`）**：
   - `Baseline` 统一检查对比期数据完整性；对比期完全缺数据时立即停止拆解并说明无法计算变化率；变化不显著时提前结束，避免强行编造原因。
4. **交互控制（`PlanRunner` & `PlanEdits`）**：
   - 工作台内明确归因问题默认自动执行，支持用户中途「停止分析」（`RunState` 协作取消）、结束后「调整计划」（增删最多 5 个拆解维度）并独立回放新轮次（保留原轮次结果）。
   - MCP 协议的 `plan_attribution` 工具仍只生成待确认计划，不自动执行。
   - 告警触发的无人值守归因由 `UnattendedAttribution` / `AgentService.attribute(...)` 以收件人权限独立执行，受频次与去重保护，审查未通过绝不附带结论。

### 4.2 会话事件流与并发安全（`SessionEventStore`）

- 执行过程中的规划、节点开始/完成/跳过、审查结果、错误与轮次结束均以带单调递增序号（`seq`）的 `SessionEvent` 持久化到 `SessionEventStore`，并通过 SSE 推送前端。
- 前端重连或回放时按连续序号合并实时事件与历史事件，杜绝重复渲染与乱序。

---

## 5. 物理隔离独立审查（`bi-review`）

独立审查模块位于 [ReviewAgent.java](../../backend/bi-review/src/main/java/io/staffos/review/ReviewAgent.java)，是整个平台**可信度防线的最后一道闸门**。

### 5.1 物理隔离保证

- 通过 `ArchitectureTest.REVIEW_IS_ISOLATED` 在编译/测试期强制限定：`io.staffos.review..` 只能依赖 JDK、JSpecify 和 `io.staffos.common..`。
- `ReviewAgent` 看不到提问上下文、模型提示词、SQL、数据库或工具源码，**只接收纯数据：`AnalysisReport`（`claims` + `evidence`）、问题要求的日期区间 `Period asked`，以及核对归因逻辑用的 `ReviewInput`**。

### 5.2 五项基本核查

| 核查项 | 规则逻辑 | 触发判定 |
| --- | --- | --- |
| **1. 结论非空** | `report.claims()` 为空时拒绝通过 | `INSUFFICIENT_EVIDENCE` |
| **2. 日期范围一致性** | 所有带 `Evidence.period` 的证据必须严格等于问题要求的 `asked` 日期；问题未指定日期时，所有证据的统计日期必须彼此完全一致 | `FAIL` |
| **3. 数值容差核对** | 每条 `Claim` 附带的每个 `Figure` 必须按 `evidenceId` + `rowMatch` 在证据表中唯一匹配到一行，且单元格为数值，偏差不超过相对容差（默认 `0.5%`，即 `0.005`） | `FAIL` |
| **4. 事实必须有数有据** | `Claim.Kind.FACT` 正文包含数字但 `figures` 为空时视为无据陈述 | `INSUFFICIENT_EVIDENCE` |
| **5. 推断必须引用证据** | `Claim.Kind.INFERENCE` 既无 `figures` 也无 `evidenceIds` 时视为凭空推断 | `INSUFFICIENT_EVIDENCE` |

### 5.3 归因逻辑核对

数字与证据一致，不代表归因成立。例如只读到部分取值时，贡献度加起来仍是 100%。`StructureReview` 从证据表重新计算，工具只说明表的含义（`Shape`），不传入计算结果。

| 检查项 | 规则 | 不满足时 |
| --- | --- | --- |
| `DECLARED` | 含贡献度的证据必须说明拆解方式 | 证据不足 |
| `CLOSURE` | 各取值的本期、对比期、变化量合计等于总数。变化量的容差以总变化为分母，因为 0.5% 的总量缺口可能占到变化量的很大一部分 | 不通过 |
| `COVERAGE` | 取值全部列出且不重复 | 未列全、脱敏后重名为证据不足，重复为不通过 |
| `CONTRIBUTION` | 变化量、贡献度重算一致，结论中的取值确实变化最大。总变化接近 0 时不应有贡献度 | 不通过 |
| `SUMMABLE` | 比率、去重计数、最大值、最小值不能有贡献度，也不能逐层定位 | 不通过 |
| `SIGNIFICANCE` | 总变化重算一致。变化不显著时，不能逐层定位或写主要原因 | 不通过 |
| `LAYERS` | 从变化最集中的维度开始。每层与完整拆解一致，上一层自身变化显著，第二层起占比过半，最多三层。写明最终取值占全部变化的比例 | 不通过，没写比例为证据不足 |
| `CAUSE` | 主要原因只能是能解释下降的故障，且影响范围的每个维度都与问题筛选、逐层定位或单维度首位一致 | 冲突为不通过，有维度没拆解过为证据不足 |

- 显著性门槛取自 `bi.platform.analysis`，由审查自己持有，不从工具输出读取。
- 最终取值占全部变化不到一半时，可信度最高为中。
- `Shape`、`Cause` 和逐层拆解的明细只交给审查，不进入会话事件、报告和接口。
- 闭合和重算只能证明算术正确，不能证明因果。

| `BI_REVIEW_STRUCTURE` | 问数与周期报告 | 告警的自动分析 |
| --- | --- | --- |
| `OFF` | 不核对 | 始终核对，未通过时不附结论，告警照常发送 |
| `SHADOW`（默认） | 只统计，审查结果不变 | 同上 |
| `ACTIVE` | 参与判定。周报未通过时停发并转人工复核 | 同上 |

启用前在 `/actuator/prometheus` 查看 `bi_review_structure_total`，按 `entry`（`chat`、`report`、`alert`）和 `result`（`sound`、`problem`）区分。`bi_review_structure_problems_total` 按检查项 `check` 统计。指标不含问句、用户和指标名。修改后重启 API 实例生效。

三个入口共用 [Reviews.java](../../backend/bi-agent/src/main/java/io/staffos/agent/Reviews.java)。周期报告的日期由任务的周期另行折算，不取自计划参数。

### 5.4 可信度定级（`Credibility`）

- 存在任意 `FAIL` → `Verdict.FAIL`，`Credibility.LOW`（阻断告警结论附带，研报显式标红提示审查未通过）
- 无 `FAIL` 但存在 `INSUFFICIENT_EVIDENCE` → `Verdict.INSUFFICIENT_EVIDENCE`，`Credibility.MEDIUM`
- 全部通过且存在未核验外部证据（`evidence.unverified == true`，如业务事件线索），或逐层定位只解释了不到一半的变化 → `Verdict.PASS`，`Credibility.MEDIUM`（封顶中可信）
- 全部通过且均为确定性查询证据 → `Verdict.PASS`，`Credibility.HIGH`

---

## 6. 持续进化与记忆（`evolution` & `memory`）

- **用户记忆（`memory`）**：支持个人常用问题收藏（`SavedQuestion`，每人上限 50 条）与回答点赞/差评反馈（`AnswerFeedback`）。
- **已验证问句（`VerifiedQuestionService`）**：记录经验证的标准问法与 `SemanticQuery`，严格按租户隔离（`SemanticModel.verifiedQueries(tenant)`），既用于推荐也作为 `SemanticQueryContextPacker` 的 Few-shot 证据。
- **沉淀检测（`SettlementDetector` & `EvolutionService`）**：从用户在对话里说出的口径或别名生成 `SettlementCard`，由管理员处理。口径修改经已验证问句回放后提交指标评审，由另一位管理员批准才生效；别名确认后生效。卡片保留触发它的那句原话供管理员核对，仅本租户管理员可见，会话删除后清空；原话不得进入反馈信号、候选、审计或外部索引。规则见[对话沉淀卡片](metric-management.md#46-对话沉淀卡片)。

---

## 7. 核心回归验证清单

- 意图与对话：`DialogueTest`、`SessionStreamTest`、`@dialogue`
- 问数与评测：`QuestionParserTest`、`FollowUpTest`、`QuestionEvaluationTest`（428 题）、`DatasetChoiceTest`、`PinnedDatasetTest`、`UnfamiliarBusinessTest`、`SemanticQueryContextPackerTest`、`EvaluationDiagnosisTest`
- 归因与审查：`AgentServiceTest`、`AgentApiTest`、`BaselineTest`、`DrilldownTest`、`LayeredDrillTest`、`AttributionGraphTest`、`ReviewAgentTest`、`StructureReviewTest`、`ReviewsTest`、`AlertAnalysisTest`、`@auto-analysis`、`@plan-isolation`、`@attribution-alert`
