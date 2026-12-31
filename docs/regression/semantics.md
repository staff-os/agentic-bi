# 词义、图谱与持续学习

业务词义建议与治理、已验证问句、图谱辅助问数、向量检索和本体增强。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 业务词义建议

修改业务词义建议时回归 HintResolverTest、QuestionEvaluationTest、`@hints` 和 `@metric-access`。同时核对 `rules.md`、`literal.md`、`ontology.md`、`changes.txt` 和 `hints.md`。组合召回另查 `transfer-oov`、`novel` 与 `holdout`，核对词表未命中、真实点选、反例和逐题回退。影子模式须保留原回复。冻结题集及摘要禁止按结果修改，新增问法独立标注。运行方法见[业务词义评测](../design/ontology-evaluation.md)。

## 业务词义后台

修改业务词义后台时另跑 HintRuntimeTest、HintGovernanceApiTest、ApiContractTest、`@hint-runtime` 和 `@hint-governance`，核对在线切换、版本冲突、跨租户隔离、反馈改评、会话删除及 `tenant-active.md`、`tenant-restored.md`。模式回退只切换租户设置，恢复映射仍须新提案和双人审批。

## 业务概念治理

业务概念治理改动回归 HintGovernanceApiTest、ApiContractTest、HintResolverTest、QuestionEvaluationTest、hints.test.ts、@hint-governance、@hints 和 @metric-access。审批须与提交分离，回放只试编译，恢复只能形成新提案。不得用管理页例题代替独立问数验证。见[概念治理](../design/hint-governance.md)。

## 持续进化

持续进化相关改动回归 LearningApiTest、QuestionApiTest、QuestionServiceTest、HintGovernanceApiTest、QuestionEvaluationTest、ApiContractTest、learning.test.ts、@learning、@hint-governance 和 @verified-question。仅显式授权的脱敏短语可以生成提案。不得把会话原文、评论或业务行复制进信号、候选、审计或外部索引；验收会话不得参与候选生成。见[持续进化](../design/continuous-learning.md)。

## 已验证问句与口径沉淀

已验证问句、差评修正或口径沉淀卡片相关改动回归 VerifiedQuestionServiceTest、VerifiedQuestionApiTest、EvolutionServiceTest、SettlementCardApiTest、GovernanceApiTest、SemanticModelTest、verified.test.ts、@settlement 和 @verified-question。沉淀卡片的口径修改只能经 `CaliberReviews` 提交指标评审，不得由确认人自行启用；待评审内容与卡片描述不一致时，不得从卡片批准。卡片可保留触发它的那句原话，仅本租户管理员可见，会话删除后必须清空，不得复制到信号、候选、审计或外部索引。口径回放须用 `QueryService.allRows` 按全部行求和，不得用预览行，取不完的问句不得参与对比。读取已验证问句须经 `SemanticModel.verifiedQueries(tenant)`，问句文本不得出现在其他租户的目录、回放、影响分析、错误提示或审计中。

## 图谱辅助问数

修改图谱辅助问数、`CatalogGraph` 或 `Discovery` 的候选时，回归 GraphAssistTest、QuestionEvaluationTest（核对 `graph.md`）、PhaseThreeApiTest、@graph-assist、@hints 和 @metric-access。问句还有没读懂的话时，图谱只能删减原选项，不得新增或提前。影子模式须保留原回复，`graph-questions.txt` 不得按结果修改。见[图谱辅助问数](../design/graph-assist.md)。

## 向量语义建议

修改向量语义建议时回归 SemanticHintIndexTest、HintResolverTest、QuestionEvaluationTest 和 @hints。真实向量对照只用隔离 H2 与本机回环服务，按[向量联合评测](../design/vector-hints.md)运行 @vector-hints 和核对 dense.md。

## 向量模型

修改向量模型时回归 EmbeddingApiTest、PhaseThreeApiTest、ModelApiTest 和 @embedding。常规浏览器回归用本地替身。真实服务联调使用隔离元数据库和演示目录，核对返回维度、实际检索引擎和访问范围。

## 本体增强与 SQL 规则采纳

修改按需召回上下文包（`SemanticQueryContextPacker`）、五层评测诊断（`EvaluationDiagnosis`）、生产 SQL 规则抽取与采纳（`QueryRuleExtractor` / `RuleValidationGate` / `CaseExpressionWriter` / `MetricRuleReader` / `RuleAdoption`）、脱敏值域画像（`FieldValueProfiler` / `OntologyEnrichmentService`）、`SemanticQueryDifference` 编辑反馈飞轮时，回归 `SemanticQueryContextPackerTest`、`EvaluationDiagnosisTest`、`QueryRuleExtractorTest`、`CaseExpressionWriterTest`、`FieldValueProfilerTest`、`SemanticQueryDifferenceTest`、`CaliberTimelineTest`、`OntologyEnrichmentApiTest`、`RuleAdoptionApiTest`、`CompilerSnapshotTest`、`ApiContractTest`、`QuestionEvaluationTest`、`@sql-rules` 与 `@query-diff`。敏感列（密级 ≥ 2 或 PII 命名）禁止取样原值，规则抽取不得执行 SQL，采纳的规则须能编译和发布，无法等价改写的写法必须拒绝，采纳的指标必须带上原 SQL 的全部过滤条件和关联、取数与原 SQL 一致，已发布的指标不得从采纳入口修改，编辑差异不得保存原始问句或过滤字面值，已验证问句示例须经 `SemanticModel.verifiedQueries(tenant)` 读取。见[本体增强](../design/ontology-enrichment.md)。
