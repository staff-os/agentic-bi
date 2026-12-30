# 本体增强：按需召回、五层评测归因、SQL 规则抽取与值域画像

**后续变更**　V68 后旧画像需重新采集。共享维度没有唯一可用来源、行权限受限或绑定变化时不提示兜底编码。通过 `BI_LLM_EXAMPLE_TENANTS` 明确允许的租户才能在模型提示中使用通过复核的示例，默认不外发。配置和校验边界见 [P0 实施与复验](nlq-p0-delivery.md)。

本文记录面向企业级大目录与复杂存量 SQL 场景的六项本体增强能力（P0、P1 与 P2），所有实现均遵循「模型只产 `semq/v1`、确定性编译与权限下推、敏感列零取样、租户强隔离、规则仅入草稿」红线。

## 整体闭环架构

```mermaid
flowchart LR
    subgraph ENRICH["建模期本体富化 (只入草稿)"]
        VP["脱敏值域画像<br/>FieldValueProfiler + FallbackValueDetector"]
        SR["生产 SQL 规则抽取与三道关<br/>QueryRuleExtractor + RuleValidationGate<br/>RuleProvenance 漂移检测"]
    end

    subgraph RUNTIME["运行期精准召回与编译"]
        CP["五路按需上下文包<br/>SemanticQueryContextPacker"]
        CT["口径切换提示与分段底表<br/>CaliberTimeline + TimePartitionBinding"]
    end

    subgraph FEEDBACK["反馈与诊断飞轮"]
        DIFF["编辑 Diff 脱敏飞轮<br/>SemanticQueryDifference → KnowledgeGaps"]
        DIAG["五层评测诊断与四因归因<br/>EvaluationDiagnosis"]
    end

    VP -->|"非敏感兜底值提示"| CP
    SR -->|"采纳关联、计算字段、指标到草稿"| CT
    CP --> CT
    CT --> DIFF
    DIFF -->|"管理员跟进或忽略"| ENRICH
    DIAG -->|"定位 ONTOLOGY / RECALL / MODEL 缺口"| ENRICH
```

## 1. 按需多路召回上下文包（`SemanticQueryContextPacker`）

- **代码位置**：[SemanticQueryContextPacker.java](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SemanticQueryContextPacker.java)、[ContextRecallBridge.java](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/ContextRecallBridge.java)、[LlmQuestionParser.java](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LlmQuestionParser.java)
- **机制**：
  - 在当前 `Scope` 可见权限内，确定性聚合五路证据：词法命中、`Discovery` 推荐、候选指标对齐的数据集维度、同租户 `VerifiedQuery`（经 `SemanticModel.verifiedQueries(tenant)` 严格隔离）以及口径场景/单位/业务过滤条件摘要。
  - 可查询指标不超过 20 个时保留目录并补齐口径证据。超过后，推荐和补齐的目标为 15 个指标、24 个维度，先加入的词法命中可能超过目标。已验证示例最多 3 个，未授权、含敏感维度或无法按当前范围编译的样例省略。
  - 密级 `>= 2` 的敏感维度绝不输出 `sampleValues` 或兜底值说明；所有召回内容均作为「候选证据」供模型参考，仍须通过 `QueryService.compile`、`preserves()` 与 `rules.stated()` 护栏校验。

## 2. 五层递进评测诊断与四因自动归因（`EvaluationDiagnosis`）

- **代码位置**：[EvaluationDiagnosis.java](../../backend/bi-app/src/test/java/io/staffos/app/eval/EvaluationDiagnosis.java)、[QuestionEvaluationTest.java](../../backend/bi-app/src/test/java/io/staffos/app/eval/QuestionEvaluationTest.java)
- **机制**：
  - 在不改动任何冻结题集期望与 `rules.md` 门禁的前提下，按五层权重（L1 协议与编译 10、L2 数据集选择 20、L3 指标与字段 20、L4 业务规则与条件 40、L5 数据结果与安全 10）量化每题得分。
  - 失败题自动归因到 `ONTOLOGY_GAP`、`RECALL_GAP`、`MODEL_MISUSE` 或 `IMPLICIT_REQUIREMENT`，并连同模型版本、词义发布版本与配置摘要一并输出到 `backend/bi-app/target/question-eval/<id>-diagnosis.md` 与 `.json`。

## 3. 生产 SQL 规则抽取与三道关校验（`QueryRuleExtractor` + `RuleValidationGate`）

- **代码位置**：[QueryRuleExtractor.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/QueryRuleExtractor.java)、[RuleValidationGate.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/RuleValidationGate.java)、[RuleProvenance.java](../../backend/bi-core/src/main/java/io/staffos/semantic/model/RuleProvenance.java)、[CaseExpressionWriter.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/CaseExpressionWriter.java)、[MetricRuleReader.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/MetricRuleReader.java)、[RuleAdoption.java](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/RuleAdoption.java)、[AdoptedRules.java](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/AdoptedRules.java)、[AdoptedMetrics.java](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/AdoptedMetrics.java)、[OntologyEnrichmentService.java](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyEnrichmentService.java)
- **机制**：
  - 复用 `SqlDatasetInspector` 的只读与已同步表校验，通过 Apache Calcite AST 纯静态抽取 `CASE WHEN` 规则组、静态业务 `WHERE` 过滤（自动跳过日期分区列）、等值 `JOIN` 关系与聚合/比率公式，**绝不执行用户 SQL**。
  - 经三道关校验防幻觉：① 归一化指纹比对；② AST 回溯定位源节点；③ 必填字段、分支连续性与表达式校验。
  - 接口：`POST /api/v1/datasets/{key}/rule-suggestions`（静态抽取与三道关校验）、`POST /api/v1/datasets/{key}/rule-suggestions/adopt`（服务端重新三道关校验，把选中的关联、`CASE WHEN`、指标公式和过滤条件加入草稿，持久化 `RuleProvenance`）、`GET/POST /api/v1/datasets/{key}/rule-drift`（按 `sourceSqlHash` 检测上游 SQL 规则漂移），仅数据管理员/平台管理员可用。
- **通用原则**：只采纳能等价改写的写法，其余说明原因并拒绝。结果只进入草稿，不保存、不发布。所选规则有一条不能采纳时，全部不采纳。
- **采纳关联**：
  - 支持内连接，以及从主表出发的左连接。`ON` 只能是主表列与关联表列相等，不能带其他条件。
  - 采纳时检查当前源数据，关联列在关联表中不唯一时拒绝，因为主表的行会被重复计算。
  - 草稿中已有相同关联时不重复添加；关联方式或关联列不同时拒绝。
- **采纳指标**：
  - 支持 `SUM`、`COUNT`、`COUNT(DISTINCT 列)`、`AVG`、`MIN`、`MAX`，以及两个聚合相除。聚合里的表达式会建成隐藏的计算字段；`COUNT(*)` 统计行数。
  - 指标总是带上原 SQL 的全部过滤条件。只支持列与固定数字或文本比较，以及 `IN`、`NOT IN`、`IS NULL`；有一个条件不能改写就拒绝。
  - 主时间字段上的连续日期范围不写进指标，由查询时选择的日期决定，并提示用户。其他日期条件拒绝。
  - 原 SQL 的关联都要在草稿中。平台只在用到某张表的字段时才关联它，因此指标没有用到内连接的表时拒绝，否则未匹配的行会被算进来。
  - 从子查询、公用表表达式取数，或使用 `UNION`、`HAVING`、`QUALIFY`、`SUM(DISTINCT …)`、`COUNT(表.*)`、乘以 100 的比率，都不能采纳。
  - 比率按小数计算。求和默认可以跨日期累加，库存、余额需要手工改为「期末值」。采纳后会列出这些提示。
  - 指标标识取 SQL 别名，不能与目录中的指标重复。已发布的指标只能走[口径评审](metric-management.md)。
- **单独采纳过滤条件**：加入草稿中尚未发布的指标，相同条件不重复添加。
- **采纳 `CASE WHEN`**：
  - 从语法树改写成计算字段表达式，列写成 `[字段标识]`，再按数据源方言试编译。`BETWEEN` 改写为等价的比较，`CASE x WHEN …` 改写为等值条件。
  - 列按 SQL 中的表别名找到物理表，再对应到草稿字段。来自子查询或 CTE、多表时没写别名、同一张表关联多次，都不猜测，直接拒绝。
  - `LIKE`、除法（整数相除在各数据库中结果不同）、子查询、日期常量、含反斜杠的文本，以及 `COALESCE`、`ABS`、`ROUND`、`UPPER`、`LOWER` 以外的函数不能采纳，请手工新建计算字段。
  - 文本结果作为维度并自动建立语义维度，数字结果作为度量，密级取引用字段中的最高值。角色可在字段页修改。
  - 不覆盖草稿中已有的字段。之前采纳的规则可以再次采纳来更新表达式，名称和维度保留。

## 4. 脱敏轻量值域画像（`FieldValueProfile`）

- **代码位置**：[FieldValueProfiler.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/FieldValueProfiler.java)、[FallbackValueDetector.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/FallbackValueDetector.java)、[FieldValueProfileStore.java](../../backend/bi-app/src/main/java/io/staffos/app/store/FieldValueProfileStore.java)、[V42__ontology_enrichment.sql](../../backend/bi-app/src/main/resources/db/migration/V42__ontology_enrichment.sql)
- **机制**：
  - 经 `DataSourceService.pool` 在 8 秒表预算、单列 2 秒超时、10,000 行采样上限内采集列统计量，低基数非敏感列（`distinctCount <= 50`）记录 Top 值并识别 `-1`/`UNKNOWN`/`N/A` 等兜底编码。
  - **敏感列零取样**：密级 `>= 2` 或命中 PII 命名规则的列仅计算库内计数，绝不读取或存储任何原值、最值或样本分布。
  - 接口：`POST /api/v1/datasets/{key}/value-profiles/refresh`、`GET /api/v1/datasets/{key}/value-profiles`，并经 `ContextRecallBridge` 为 `SemanticQueryContextPacker` 注入非敏感维度的兜底值提示。
- **前端入口**：[ModelingAdvice.tsx](../../frontend/src/components/dataset/ModelingAdvice.tsx) 在自动建模弹窗内以默认折叠的 `<details>` 分区集成「值域画像与兜底值检测」及「从生产 SQL 抽取业务规则」（[RuleSuggestions.tsx](../../frontend/src/components/dataset/RuleSuggestions.tsx)，支持勾选关联、`CASE WHEN`、指标和过滤条件采纳到草稿、撤销及上游 SQL 变化提示），沿用石墨极简 Token、`.bi-table` 与 `.bi-num` 等宽数字规范。

## 5. `SemanticQuery` 编辑 Diff 反馈飞轮（P2-1）

- **代码位置**：[SemanticQueryDifference.java](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQueryDifference.java)、[V43__semantic_query_difference.sql](../../backend/bi-app/src/main/resources/db/migration/V43__semantic_query_difference.sql)、[SemanticQueryDifferenceStore.java](../../backend/bi-app/src/main/java/io/staffos/app/store/SemanticQueryDifferenceStore.java)、[OntologyEnrichmentController.java](../../backend/bi-app/src/main/java/io/staffos/app/web/OntologyEnrichmentController.java)、[AnalysisWorkbench.tsx](../../frontend/src/components/analysis/AnalysisWorkbench.tsx)、[QueryDifferences.tsx](../../frontend/src/components/QueryDifferences.tsx)、[V46__query_difference_review.sql](../../backend/bi-app/src/main/resources/db/migration/V46__query_difference_review.sql)
- **机制**：
  - 对比 AI 初稿 `SemanticQuery` 与人工编辑后的 `SemanticQuery`，仅提取脱敏结构化差异（`DATASET_SWITCHED`、`METRIC_REPLACED`、`FILTER_ADDED`、`DIMENSION_CHANGED` 等），**严禁记录原始问句文本、业务行或敏感过滤原值**。
  - 用户从问数点击「在分析中打开」并手工修改执行查询后，`AnalysisWorkbench` 异步去重上报脱敏结构化差异（绝不阻塞取数）；管理员在「企业 → 口径治理 → 知识缺口」页面查看按租户聚合的高频编辑模式（`POST/GET /api/v1/semantic/query-differences`）。
  - 按编辑内容、数据集和编辑后使用的指标归组。指标只保存目录中存在的标识，升级前的记录没有指标。
- **后续操作**：
  - 每条差异给出下一步建议，可以直接打开指标、数据集或概念目录。平台不记录过滤取值，因此不自动生成口径，修改仍走口径评审或概念提案。
  - 「标记已处理」后不再列出，再次出现时重新列出并从头计数。「忽略」后不再列出。两者都能在处理记录中恢复，并写入审计。
  - 接口：`POST /api/v1/semantic/query-differences/review`、`GET /api/v1/semantic/query-differences/reviews`，仅数据管理员和平台管理员可用，按租户隔离。

## 6. 按业务日期的口径提示与底表切换（P2-2）

两项都从页面配置，经评审或发布后进入语义层，对问数、自助分析和看板同时生效。

- **代码位置**：[CaliberTimeline.java](../../backend/bi-engine/src/main/java/io/staffos/query/compile/CaliberTimeline.java)、[BaseTables.java](../../backend/bi-engine/src/main/java/io/staffos/query/compile/BaseTables.java)、[TableFamily.java](../../backend/bi-core/src/main/java/io/staffos/semantic/model/TableFamily.java)、[TimePartitionBinding.java](../../backend/bi-core/src/main/java/io/staffos/semantic/model/TimePartitionBinding.java)、[SegmentChecks.java](../../backend/bi-domain/src/main/java/io/staffos/modeling/SegmentChecks.java)、[SegmentsPanel.tsx](../../frontend/src/components/dataset/SegmentsPanel.tsx)
- **口径生效日期**：在「指标目录 → 修改口径」填写。查询日期跨过切换日时，结果下方提示涉及哪几个口径，并写明本次各日期统一按哪个口径计算。它只提示，不改变取数，规则见[指标管理 §5.5](metric-management.md#55-口径生效日期)。
- **分段底表**：在「数据集 → 表关系 → 按日期切换底表」配置各段的物理表和起止日期。编译时按主时间字段的查询范围选表：
  - 只落在一段时直接读取那张表。
  - 跨段时用 `UNION ALL` 合并，只取本次用到的列。每段用绑定参数限制自己的日期，同一天只来自一张表。
  - 有日期没有对应的底表时拒绝查询，不返回偏小的结果。
  - 标识符按数据源方言引用。行列权限、SQL 网关和字段血缘覆盖每一张底表。
  - 没有配置分段的数据集，生成的 SQL 与原来完全相同。

  配置规则与特殊情形见[数据集建模 §5.9](dataset-modeling.md#59-按日期切换底表)。

## 回归覆盖范围

- 后端：`SemanticQueryContextPackerTest`、`EvaluationDiagnosisTest`、`QueryRuleExtractorTest`、`CaseExpressionWriterTest`、`FieldValueProfilerTest`、`SemanticQueryDifferenceTest`、`CaliberTimelineTest`、`TableFamilyTest`、`CaliberDatesTest`、`SegmentedTablesTest`、`DateSwitchApiTest`、`OntologyEnrichmentApiTest`、`RuleAdoptionApiTest`（采纳后的取数与直接运行原 SQL 逐项比对）、`CompilerSnapshotTest`、`BaselineTest`、`ApiContractTest`、`QuestionEvaluationTest`、`AutoModelerTest`。
- 前端：`modelAdvice.test.ts`、`dataset.test.ts`、`metrics.test.ts`、`formGuardrails.test.ts`（`npm run check && npm run build`）。
- 浏览器：`@sql-rules`（采纳关联和指标、拒绝原因、发布）、`@query-diff`（跟进、处理、恢复编辑差异）、`@date-switch`（配置分段、空档拒绝、跨段合计、口径生效日期评审、三处提示、回滚）。
