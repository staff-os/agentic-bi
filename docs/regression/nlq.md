# 问数理解与计算

问句解析、条件与指标绑定、计算、时间、单表识别、语言包和问数评测。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 解析、澄清与模型提示词

修改问数解析、澄清、候选召回或模型提示词时，运行 ConditionsTest、CalculationsTest、RatioTest、UnsupportedConditionsTest、TabularQuestionTest 和 QuestionEvaluationTest，对比 `backend/bi-app/target/question-eval/rules.md` 的正确率和错误执行率。统一回归集共 428 题。按变化排名、两个指标的变化条件和后 N% 另跑 ChangeRankTest 和 `@change-rank`。两个指标相除时另跑 `@question-ratio`，已发布的同公式指标优先于临时计算。修改计量词、指标绑定或模型补全时，核对 92 道专项题中 60 道澄清和 32 道正常问法，并回归 `@metric-requirements`。模型补全另用固定回复检查无关指标、分组与筛选。题集按业务含义标注，不得为了通过测试改动期望，规则见 [问数评测集](../design/question-evaluation.md) 与 [单表问数](../design/single-table-qa.md)。

## 准确性三项核验

修改[问数准确性三项核验](../design/nlq-accuracy-p0.md)时，联跑 NumberAuditTest、PaymentAuditTest、BindingAuditTest、QuestionEvidenceTest、QuestionCheckTest、BusinessPlanCheckTest、BusinessTurnApiTest、QuestionEvaluationTest、JoinAuditTest、RelationAuditTest、RelationAuditApiTest、AutoModelerTest、ApiContractTest、@relation-audit 与 @business-chat。对照 OFF、SHADOW、ACTIVE 的逐题结果，缺参考、截断或未覆盖不得计为数字正确。对话对象确认区分统计范围和归属时点。普通目录不主动全量扫库，自动关联超出有限核验范围须由管理员显式授权复验，发布时重新检查。

## 条件守恒

修改已有查询从 `SemanticQuery.edit()`、`TimeSpec.edit()` 或 `QuestionFrame.edit()` 起步，EditorTest 确认修改入口不漏任何组成部分。新增协议字段须在 QuestionConservationTest 登记可执行的删除反例或豁免原因。直接构造查询和追问帧的位置受 `scripts/no-new-violations.mjs` 约束。用临时新增字段、额外排序、投影、明细及无法回放的派生式做反例，核对正确候选仍可采纳。LanguagePackTest 额外拦截后端生产 Java、JSON 中复制的题号和超过六个字符的固定问句字面量。

修改问句解析、模型结果核对或查询结构时运行 QuestionConservationTest。它用替身模型返回改动过的查询，确认都不会被采纳：

- **少一个条件**：逐类删除时间、范围、粒度、日期类型、对比、筛选、分组、门槛、公式、指标、条数和排名，并把“或者”改成“并且”。
- **多一个限制**：自行加上条件子集、逐条明细、没有排名依据的条数或额外公式。这些限制会改变数字，理解说明里却看不出来。

模型补全指标的问法须先确认完整答案会被采纳，再确认缺条件时退回澄清，全部拒绝不算通过。用户没有要求时的默认展示顺序不算条件。

测试按 `SemanticQuery` 及其引用的各层 record 列出全部组成部分。新增字段后测试会失败并指出字段名，须补上对应用例，或写明豁免原因。固定题集没有覆盖的条件，把问法加到测试的 `MORE`。

`LlmQuestionParser` 核对模型结果时，`Extra` 的内容整体比较，不得改成逐项列举。从已有查询或追问帧改写时使用 `withTime`、`withLimit`、`with`、`extended` 等方法，不要逐项手抄。产品代码中 `new SemanticQuery(` 和 `new QuestionFrame(` 的数量只减不增。

修改追问合并（`FollowUps`）、直接改写（`QueryEdits`）、数据集选择（`DatasetPicker`）或输出要求（`OutputRequirements`）时运行 EditConservationTest：

- **追问**：没有提到的条件保持不变。随之不再成立的条件，移除说明里必须写明，说不清时追问。上一轮从最低的取起，本轮只说“前2名”、没换指标或分组时，仍从最低的取起，明确说“最高”或“从高到低”才改变。
- **直接改写**：除说到的部分外完全相同，否则不改。
- **模型补充追问**：不能去掉或替换已有条件。
- **选择数据集**：重新解析只能补回漏掉的条件，不能再丢条件。

追问帧新增组成部分后，测试会要求补上用到它的上一轮问法。

## 证据规则

改动[问数与建模的证据规则](../design/nlq-audit.md)时，加跑 IdentifierSensitivityTest、StructureEvidenceTest、PhysicalColumnProtectionTest、TermVectorsTest、MemberComplementTest、MetricSequenceTest、ThresholdProofTest、TableWordingTest 与 @question-calculations。含义不得依赖展示标签或示例库字段名。核对同名无注释列、同义词冲突、推断排除、先排序后截取及数值条件连接关系。

## 语言包与用语

扩展建模和问数用语时按[语言包约定](../design/language-packs.md)使用已有语义键。按语言和用途维护字面量，禁止把多语言词表、业务专名或题目堆入 Java 正则和集合。语法、授权与单位换算由代码校验。联跑 VocabularyTest、LanguagePackTest、BusinessTermsTest、MultilingualQueriesTest、ConditionalQueriesTest、EditRecoveryTest、QuestionPilotTest 与 QuestionEvaluationTest。组合入口另查 @query-pilots、@modeling-plans、@clarification-edit、@dataset-choice。核对文字边界、同词异义、未识别条件、否定和既有日期表达。

## 业务默认时间

修改[业务默认时间](../design/question-time.md)时，联跑 QueryPeriodsTest、QuestionTimeTest、BusinessPeriodTest、PinnedDatasetTest、TimeResolverTest、TableFamilyTest、AnalysisServiceTest、DashboardRulesTest、QuestionEvaluationTest、queryTime.test.ts、@default-time、@chat-upload、@query-reuse、@rolling-compare。核对显式时间、原始语义和实际区间，最新快照按当前可见行和筛选选日，未指定时间不能由模型或前端自行补齐。历史题回放与新业务规则实测分开报告。

## 问数 P0

修改[问数 P0](../design/nlq-p0-delivery.md)时按范围追加 BindingAuditTest、EvaluationDiagnosisTest、ProfileBindingTest、OntologyEnrichmentApiTest、AutoModelApiTest、QuestionCheckTest、CatalogRequestTest 与 PlanVerifierTest。对照 OFF、SHADOW、ACTIVE 和 `-Dbi.eval.nlu=true` 的结果。核查示例与画像的来源、字段绑定和权限。未覆盖或缺参考轮次不得标为正确，独立盲测材料和逐题成绩放在仓库外。

## 问数 P2

修改[问数 P2](../design/nlq-p2-delivery.md)时联跑 MultilingualQueriesTest、GroupingTermsTest、FollowUpTest、TableWordingTest、SemanticQueryContextPackerTest、QuestionPilotTest、RelationBindingTest、HistoricalPostgresTest、OntologyApiTest、ApiContractTest、QuestionEvaluationTest、business.test.ts、@query-pilots 与 @business-object。分开核对多语言关闭、观察和生效，确认前不得取数。每个事实的授权、时间、身份与关系凭证分别验证。跨事实核对缺侧、空值、零分母及切换时点。真实驱动仅使用专用隔离库。自动建模与人工确认模型分开评分，首测和工程复测分开报告。

## 问数 P3

修改[问数 P3](../design/nlq-p3-delivery.md)时联跑 BusinessTermsTest、SharedDimensionsTest、SqlDatasetServiceTest、DatabasePlannerTest、ModelingPlanApiTest、ConditionalQueriesTest、MultilingualQueriesTest、QuestionPilotTest、QueryRequirementsTest、EditRecoveryTest、QuestionEvaluationTest、ApiContractTest、PlanReview.test.tsx、@modeling-plans、@query-pilots 和 @dataset-choice。核实同名异义、复合键顺序及外键角色、密级上调、正式定义重启恢复、逐行与汇总门槛、单价分母、分组编辑中断、旧任务兼容和关闭观察对照。盲测从原库同步起步，不补别名、共享键或答案，不手选数据集，正确出数与正确停止分开统计。

## 陌生业务泛化 P0

实施[陌生业务泛化六项 P0](../design/generalization-p0.md)时，按[独立验证设计](../design/generalization-validation.md)分别验证原始数据辅助建模、人工确认模型问数和完整多轮任务。不得按题号、原句、业务专名、固定数据或测试环境写特判，也不得把保留问法写入初始化、提示词或词义配置。通用规则需有跨域正例、最小反例和缺证据时的安全停止用例。首测材料与逐题成绩留在仓库外。

## 实体、比例、连续变化与自动选数据集

修改实体查找、比例、连续变化、「或」条件、单条记录条件、明细追问或关联推荐时，回归 UnfamiliarBusinessTest、SingleCharacterTest、LeftoverTest、UnitDivisionTest、UnitOperandTest、PilotFallbackTest、ShareOfWholeTest、SourceSubjectTest、GroupOwnerTest、CompoundQuestionsTest、EntityNamesTest、BusinessNamesTest、AutoModelerTest、CalculationExecutionTest 和 alertFromAnswer.test.ts。`holdout.txt`、`retest.txt` 及其业务库已冻结，不得按结果修改。新增业务另建题集，运行前记录摘要，首次成绩单独记录。自动选数据集（`DatasetPicker`、`DatasetChoices`）另跑 DatasetChoiceTest、DatasetChoiceApiTest、TenantIsolationTest、datasetChoice.test.ts 和 @dataset-choice：错误执行必须为 0，影子模式须保留原回复，`datasets/holdout.txt` 与 `school.sql` 已冻结。限定一份数据的问数另跑 PinnedDatasetTest 和 TabularQuestionTest，`tables/holdout.txt` 与 `library.sql` 已冻结。单表识别的结果只有在 `TableFollowUp` 能完整还原条件时才可追问。维度取值只能经 `QueryService.values` 按提问人权限读取。见[陌生业务库问数](../design/unfamiliar-business.md)。

## 单表识别

修改单表识别（`TableIntent`、`TableTarget`、`TableNames`、`TableUnread`）时，另跑 TableWordingTest、TabularQuestionTest 和 PinnedDatasetTest：没有用到的词必须追问，不得忽略；用来筛选的列不得当作计数对象；名称对应多个取值时不得替用户选。公开 TableQA 题只检查有没有退步，错误执行不得增加。`bi_question_unclear_total` 只记原因码。

## 口语首问

修改口语首问（SpokenQuery、SpokenMetrics）时另跑 SpokenQueryTest、DatasetChoiceTest、DatasetChoiceApiTest、PinnedDatasetTest 与 @dataset-choice。核对未识别条件、并列要求、来源和分组歧义、空值以及用户可见取值。固定题集保持不变，分别记录开关两侧的错误执行和原正确题回退。

## 临时计算

修改临时计算（ProjectedMeasure、SpokenCalculations）时回归 ProjectedMeasureTest、SpokenQueryTest、QueryExecutionTest、TimeResolverTest 和 CompilerSnapshotTest，核实空值、有效分母、条件聚合、行权限和缓存隔离。

## 连接词与费用简称

改动问数连接词或费用简称时核对 BusinessMeasuresTest、QuestionParserTest 和 UnsupportedConditionsTest，覆盖缺少指标、否定和模型漏选条件。排名摘要与小比率显示回归 ChartAdvisorTest、sse.test.ts 和 @question-ratio。截断结果不得推断全部分组数。

## 成员数量与逐行计价

调整成员数量、原始字段判空或逐行计价时，联跑 MemberRequirementsTest、SpokenBindingTest、ObservationClarificationTest、RowCostTest、LineageTraceTest、ComposedQueryTest、queryReuse.test.ts、@query-reuse 和 @field-lineage。单价与数量各自检查授权和当前发布口径。计价的两个字段都需要保留血缘。来源字典要复核来源、版本、字段键及量纲。原表建议、补说明结果、人工修订后问数分开统计，参见[第五轮](../design/generalization-round-five.md)。

## 逐行比较与多条件追问

修改逐行字段比较、按基数换算或多条件追问时，同时回归 BusinessMeasuresTest、ComposedQueryTest、SpokenLanguageTest、QueryParserTest、LineageTraceTest、queryReuse.test.ts、@query-reuse 和 @field-lineage。字段比较的两端都须在当前授权模型中绑定；不能通过拼接原始输入、退回常量比较或只保留分子得到答案。验证时额外核对实际澄清文案，不能只依赖原句回显。

## 汇总差额、集合计数与空值

修改汇总差额、集合计数或空值判断时，另查 SpokenCompositionTest、BusinessMeasuresTest 与 ComposedQueryTest。分组后的差额占比须同时核对数值、单位、摘要、图表和追问排序列。空值与零分开测试，取值集合按当前权限查验。自动建模的人次与人数回归 AutoModelApiTest。复核评分时区分基础指标和实际派生列，保留原判定。

## 成对筛选与共同范围比例

修改成对筛选、排名复述或共同范围比例时，核查 BusinessMeasuresTest、SpokenCompositionTest、SpokenLanguageTest、DatasetChoiceApiTest 和 @dataset-choice。配对失败不得退回各列独立多选。文件单位识别另查 AutoModelApiTest，原始表头建模与补充字段说明后的结果必须分开报告。

## 分组、同名维度与计划确认

问数分组、同名维度或计划确认相关改动可使用 `@file-breakdown` 和 `@weekly-confirm` 回归。测试包含两种文件格式、同名维度追问、自动周报与历史回放。
