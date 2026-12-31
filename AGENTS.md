# AGENTS.md — 智析 BI（agentic-bi）仓库协作与工程指南

> **项目定位**：基于可演进语义本体的企业级 AI 数据智能体（Agentic BI）。

本文件为所有在 `bi-platform` 仓库中协作的开发者与 AI Agent 提供全局架构边界、UI 设计规范引用与交付门禁。子模块规范见 [`frontend/AGENTS.md`](./frontend/AGENTS.md) 与 [`e2e/AGENTS.md`](./e2e/AGENTS.md)。

## 1. 仓库结构

- `backend/`：Spring Boot 4（Java 21）模块化单体后端（语义查询协议 SemQ / `semq/v1`、Apache Calcite、快慢双路径 Agent、隔离审查 `bi-review`、行列级权限引擎）
- `frontend/`：React 19 + TypeScript + HeroUI v3 + Tailwind CSS v4 + ECharts 6 前端工作台
- `e2e/`：Playwright + Cucumber 端到端与 WCAG 2.1 AA 无障碍回归套件
- `docs/`：架构与功能设计文档（`docs/design/`）、OpenAPI 接口契约（`docs/api/`）与演示截图/架构图资产（`docs/assets/`）

## 2. UI 设计系统强制约束

进行任何前端界面开发、样式调整或组件重构前，**必须先阅读**：
1. 根目录 [`DESIGN.md`](./DESIGN.md)：**石墨极简（Monochrome Graphite）** 设计 Token、85/10/5 色彩克制定律、双栏研报架构（Dialogue + Research Artifact）规范。
2. [`frontend/AGENTS.md`](./frontend/AGENTS.md)：HeroUI v3 / Tailwind v4 类名防碰撞规则、表单排版 5 条铁律、E2E 语义钩子清单。

**核心红线**：
- 严禁回退为高饱和蓝气泡、多色亮绿「完成」药丸堆砌或无层次灰框布局；一切颜色必须绑定 `src/styles/tokens.css` 语义变量。
- 对话区底部 `Composer` 必须采用零遮挡停靠布局（`shrink-0`），不得浮盖裁切对话正文。
- 调整口径卡片时核对 `DialogueReply.test.tsx` 和 `@dialogue`，保留完整计算条件，无法识别的消息显示原文。
- 调整数据集卡片时回归 `@dialogue`，覆盖折叠项搜索、输入框与卡片双向同步、选择上限和草稿保留。搜索仅限本轮回复已提供的目录。
- 所有改动必须完整保留 `docs/design/ui-design-system.md` 第 5 节列出的无障碍角色与 E2E 语义类名。

## 3. 构建与验证门禁

**推送与建 PR 自动预检**。按[预检手册](docs/design/pre-pr.md)在当前工作树首次运行 `node scripts/pre-pr.mjs --install 测试机SSH别名`。仅向授权测试机发送已审阅的本项目提交。提交候选后执行 `node scripts/pre-pr.mjs --auto`，普通推送由 pre-push 核验版本，缺有效报告自动执行。获准建 PR 时统一用 `node scripts/pre-pr.mjs --create "标题" 仓库外正文文件`。修复、变基或主线更新后重新预检。不得跳过钩子、直接创建 PR 或拿快速检查、旧报告放行。保留下面各专项要求，未覆盖的另跑。

可空访问器先取局部变量再判空使用，按业务约定区分必填值与空集合。后端必须覆盖 SpotBugs、契约、SQL 快照和 Docker 测试。接口变化先审阅差异，不得自动接受快照。对话改动核对无模型兜底、访客权限、限定范围、上下文指代、纯列表和主题推荐。修改预检、钩子或 Maven 预取时运行 `node --test scripts/pre-pr.test.mjs`、`bash scripts/prepare-maven.test.sh` 和测试机全量预检，核对失败拦截、版本变化和分片并集。

修改[问数准确性三项核验](docs/design/nlq-accuracy-p0.md)时，联跑 NumberAuditTest、PaymentAuditTest、BindingAuditTest、QuestionEvidenceTest、QuestionCheckTest、BusinessPlanCheckTest、BusinessTurnApiTest、QuestionEvaluationTest、JoinAuditTest、RelationAuditTest、RelationAuditApiTest、AutoModelerTest、ApiContractTest、@relation-audit 与 @business-chat。对照 OFF、SHADOW、ACTIVE 的逐题结果，缺参考、截断或未覆盖不得计为数字正确。对话对象确认区分统计范围和归属时点。普通目录不主动全量扫库，自动关联超出有限核验范围须由管理员显式授权复验，发布时重新检查。

修改[问数请求限流](docs/design/question-limits.md)时，联跑 GovernanceTest、RateLimitInterceptorTest、RequestLimitApiTest、QuestionGateTest、AgentApiTest、SessionStreamTest、api.test.ts、useModelOptions.test.tsx 和 @question-conflict。核对同账号跨会话共享额度、不同租户隔离、读历史与提问互不占用、回执和事件流分别计数。429 后只允许事件流自动重连，不能自动重发写请求。修改文件口径展示时核对 lineage.test.ts、@chat-upload、@field-lineage，确认切回旧回答仍展示该轮的口径。

无人值守工单按 [bi-unattended](.agents/skills/bi-unattended/SKILL.md) 处理。默认一次 drain 后退出，模型只提出本地候选。执行器变更须跑 python -B -m unittest discover -s scripts/bi_worker，真实构建限定在测试环境。

改动 Agent、诊断或验收判据时使用 [bi-agent-eval](.agents/skills/bi-agent-eval/SKILL.md) 的固定回归，保留旧题与独立反例。按[评测说明](docs/design/bi-agent-eval.md)区分规则回放、真实会话及未复现，出现退化不得以总分替代单项核验。

截图报障、诊断和同类排查使用 [bi-triage](.agents/skills/bi-triage/SKILL.md)，先核对角色、提交、实际部署和反例。验收前查 [bi-verify](.agents/skills/bi-verify/SKILL.md)，按[验收说明](docs/design/bi-verify.md)记录修复前后与未测范围。新增、调整 E2E 路径须同步[功能地图](.agents/skills/bi-verify/references/map.md)，在 e2e 执行 `npm run check:scenarios`。模拟网关与真实 StaffOS 登录分别报告。

修改[业务默认时间](docs/design/question-time.md)时，联跑 QueryPeriodsTest、QuestionTimeTest、BusinessPeriodTest、PinnedDatasetTest、TimeResolverTest、TableFamilyTest、AnalysisServiceTest、DashboardRulesTest、QuestionEvaluationTest、queryTime.test.ts、@default-time、@chat-upload、@query-reuse、@rolling-compare。核对显式时间、原始语义和实际区间，最新快照按当前可见行和筛选选日，未指定时间不能由模型或前端自行补齐。历史题回放与新业务规则实测分开报告。

扩展建模和问数用语时按[语言包约定](docs/design/language-packs.md)使用已有语义键。按语言和用途维护字面量，禁止把多语言词表、业务专名或题目堆入 Java 正则和集合。语法、授权与单位换算由代码校验。联跑 VocabularyTest、LanguagePackTest、BusinessTermsTest、MultilingualQueriesTest、ConditionalQueriesTest、EditRecoveryTest、QuestionPilotTest 与 QuestionEvaluationTest。组合入口另查 @query-pilots、@modeling-plans、@clarification-edit、@dataset-choice。核对文字边界、同词异义、未识别条件、否定和既有日期表达。

改动[问数与建模的证据规则](docs/design/nlq-audit.md)时，加跑 IdentifierSensitivityTest、StructureEvidenceTest、PhysicalColumnProtectionTest、TermVectorsTest、MemberComplementTest、MetricSequenceTest、ThresholdProofTest、TableWordingTest 与 @question-calculations。含义不得依赖展示标签或示例库字段名。核对同名无注释列、同义词冲突、推断排除、先排序后截取及数值条件连接关系。

修改[整库模型推断与实体对齐](docs/design/semantic-inference.md)时，回归 SemanticInferenceTest、SemanticModelingApiTest、EntityEvidenceTest、ColumnEvidenceTest、SharedDimensionsTest、ModelingPlanApiTest、ModelUsageFailureTest、BusinessMeasuresTest、QuestionEvaluationTest、@modeling-plans、@auto-model、@query-pilots、@models 和 @operation-desk。模型回归用回环替身，独立验收的合成材料和结果放仓库外。核对公开字段范围、关闭零调用、观察不写入、反查失败、原名冲突、复合键配对、角色歧义、发布前凭证失效。确认与恢复不得再次请求生成别名。

修改[大模型结构化语义意图解析](docs/design/semantic-intent-parsing.md)（`SemanticIntent`、`IntentCatalogContext`、`SemanticIntentVerifier`、`IntentFilterBinder`、`LlmQuestionParser`）时，回归 SemanticIntentParsingTest、QuestionParserTest、FollowUpTest、DialogueTest、SemanticQueryContextPackerTest、LanguagePackTest、ModelApiTest、TabularQuestionTest 及 `node backend/verify.mjs`。核对租户与列密级隔离、自由文本备注不盲采、行级筛选与汇总门槛分离、跨事实共享维度安全检查、时间防幻觉与授权实体核验；不得把业务专名或盲测题写入提示词。

修改[问数 P0](docs/design/nlq-p0-delivery.md)时按范围追加 BindingAuditTest、EvaluationDiagnosisTest、ProfileBindingTest、OntologyEnrichmentApiTest、AutoModelApiTest、QuestionCheckTest、CatalogRequestTest 与 PlanVerifierTest。对照 OFF、SHADOW、ACTIVE 和 `-Dbi.eval.nlu=true` 的结果。核查示例与画像的来源、字段绑定和权限。未覆盖或缺参考轮次不得标为正确，独立盲测材料和逐题成绩放在仓库外。

修改[对话中的对象问数](docs/design/unified-business-questions.md)时，联跑 BusinessRoutingTest、BusinessTurnApiTest、QuestionGateTest、AgentApiTest、SessionStreamTest、QuestionPilotTest、OntologyApiTest、HistoricalPostgresTest、ApiContractTest、QuestionEvaluationTest、BusinessChoiceCard.test.tsx、workspace.test.ts、@business-chat、@query-pilots 和 @question-conflict。验证三种模式、旧客户端、范围切换、补充条件、重复确认和撤票。确认前不得执行结果查询，统计时间与观察时点分开核对。

修改[问数 P2](docs/design/nlq-p2-delivery.md)时联跑 MultilingualQueriesTest、GroupingTermsTest、FollowUpTest、TableWordingTest、SemanticQueryContextPackerTest、QuestionPilotTest、RelationBindingTest、HistoricalPostgresTest、OntologyApiTest、ApiContractTest、QuestionEvaluationTest、business.test.ts、@query-pilots 与 @business-object。分开核对多语言关闭、观察和生效，确认前不得取数。每个事实的授权、时间、身份与关系凭证分别验证。跨事实核对缺侧、空值、零分母及切换时点。真实驱动仅使用专用隔离库。自动建模与人工确认模型分开评分，首测和工程复测分开报告。

修改[问数 P3](docs/design/nlq-p3-delivery.md)时联跑 BusinessTermsTest、SharedDimensionsTest、SqlDatasetServiceTest、DatabasePlannerTest、ModelingPlanApiTest、ConditionalQueriesTest、MultilingualQueriesTest、QuestionPilotTest、QueryRequirementsTest、EditRecoveryTest、QuestionEvaluationTest、ApiContractTest、PlanReview.test.tsx、@modeling-plans、@query-pilots 和 @dataset-choice。核实同名异义、复合键顺序及外键角色、密级上调、正式定义重启恢复、逐行与汇总门槛、单价分母、分组编辑中断、旧任务兼容和关闭观察对照。盲测从原库同步起步，不补别名、共享键或答案，不手选数据集，正确出数与正确停止分开统计。

修改问数派发和会话并发时，联跑 QuestionGateTest、AgentApiTest 和 @question-conflict。请求冲突需在接口确认接收前返回，派发失败要释放占位。重试时保留原草稿和数据范围。

更改澄清、选项回放或编辑器时，补跑 ChoiceReplayTest、MultiChoiceReplayTest、ClarificationOptionsTest、MetricChoicesTest、AlternativesTest、EditRecoveryTest、HintRuntimeTest、LearningApiTest、QuestionEvaluationTest、DashboardApiTest 和 @clarification-edit。每个可提交按钮在独立会话内先出卡再点击，检查连续消歧不回到旧卡，归因、看板和单表限定也要覆盖。检查过期、伪造、条件删减、历史点选以及合法局部指标选择。完整指标改问须验证确认前不取数，点选一次后保留时间、分组和筛选。失效选项不得进入取数、缓存或分析。

涉及条件保留、澄清修订、连续编辑或数量与价格的换算时，联跑 QueryRequirementsTest、CatalogRequestTest、MemberProbeTest、EditRecoveryTest、RowCostTest、AutoModelApiTest、QuestionEvaluationTest、queryReuse.test.ts、@clarification-edit、@query-reuse 和 @field-lineage。取消排名限制后仍要核对排序方向，按变化排名与普通排名分开验证。编辑原问题不得发送查询或覆盖草稿。未发布的价格分母、未经核实的去重键和失败的编辑不得参与自动取数。补充工程回归、封存首测与人工修订分开报告，见[第六轮](docs/design/generalization-round-six.md)。

调整成员数量、原始字段判空或逐行计价时，联跑 MemberRequirementsTest、SpokenBindingTest、ObservationClarificationTest、RowCostTest、LineageTraceTest、ComposedQueryTest、queryReuse.test.ts、@query-reuse 和 @field-lineage。单价与数量各自检查授权和当前发布口径。计价的两个字段都需要保留血缘。来源字典要复核来源、版本、字段键及量纲。原表建议、补说明结果、人工修订后问数分开统计，参见[第五轮](docs/design/generalization-round-five.md)。

按目标并行交付见 [bi-delivery](.agents/skills/bi-delivery/SKILL.md)。修改 PR 审查门禁时运行 `node --test scripts/codex-review.test.mjs`、actionlint 和 YAML 检查，按[交付说明](docs/design/codex-delivery.md)核对真实提交状态。审查工作流只读主线脚本，不得执行候选代码。

改动问数连接词或费用简称时核对 BusinessMeasuresTest、QuestionParserTest 和 UnsupportedConditionsTest，覆盖缺少指标、否定和模型漏选条件。排名摘要与小比率显示回归 ChartAdvisorTest、sse.test.ts 和 @question-ratio。截断结果不得推断全部分组数。

- 接口测试默认继承 `ApiTestSupport` 复用 Spring 环境。需要单独修改元数据的测试可继承 `IsolatedApiTestSupport` 并指定独立 H2 元数据库，测试类结束即释放环境。禁止关闭组件初始化或共用可变元数据来缩短检查时间。问数评测可加 `-Dbi.eval.workers=1` 串行核对逐题结果。
- 后端本地全量验证可在根目录运行 `node backend/verify.mjs`，或在 `backend/` 运行 `./mvnw -B -ntp verify`，均覆盖下述快速门禁和本地测试，无需重复运行。CI 使用标准 `verify -Pci`。新增模块、调整 Maven 执行 ID 或增加门禁时同步核对[并行检查](docs/design/backend-verification.md)与标准生命周期。新增 `io.staffos` 之外的 Java 包时同步调整 JaCoCo 的 `prepare-agent` 插桩范围。
- 修改 `.github/workflows/ci.yml` 时执行 actionlint 和 YAML 检查。按[分组验证说明](docs/design/backend-verification.md#github-actions)核对各模块的测试、覆盖率和 Docker 用例，以及浏览器各片的场景并集与重复项。计时从工作流创建到 `result` 完成。
- **前端门禁**（在 `frontend/` 下执行）：
  ```bash
  npm run check   # prettier + eslint(--max-warnings 0) + tsc + vitest(含 formGuardrails)
  npm run build   # 生产构建校验
  ```
- **后端验证**（如改动 Java 代码）：在 `backend/` 执行快速门禁 `./mvnw -B -ntp validate spotless:check checkstyle:check`（涵盖 Maven Enforcer JDK 21+/Maven 3.9.6+/禁重复依赖、Spotless `google-java-format` AOSP 4 空格格式化——绑定在 `compile` 阶段自动检查——与 Checkstyle 含 EOF LF 校验；根目录提供 `.editorconfig` 统一缩进与换行），以及 `mvn test` 或对应模块测试。
- **仓库文本与配置门禁**（在仓库根目录执行，CI `guards` 车道自动运行）：
  ```bash
  node scripts/check-text-hygiene.mjs       # 全仓文本 LF 换行与 EOF 换行检查（--fix 自动修复）
  yamllint -c config/lint/.yamllint.yml .   # YAML 结构与格式校验
  ```
  同时 CI 运行 `codespell`（白名单见 `config/lint/.codespell.ignorewords`，忽略路径见 `config/lint/.codespell.skip`）、`scripts/no-new-violations.mjs` 与 `gitleaks`。
- **镜像发布与部署**：修改 `.github/workflows/publish-images.yml`、`Dockerfile` 或部署 Compose 时，检查 Actions 语法、Compose 变量展开及前后端版本一致性；保留独立体验 `web` 与平台部署 `web-platform` 的 Nginx 配置区别。运行环境与验证边界见 [镜像发布说明](docs/design/container-publishing.md)。
- 修改消息中心、告警或订阅手动运行时回归 `@messages`（含 `@inbox-race` 及订阅告警无障碍场景）。未读筛选回归 `@unread-inbox`，先筛选再取最近 200 条，已读后保留类型和未读筛选。仅展开明细不标记已读，按收件人核对展开后的表格。被驳回的指标变更必须直接展示评审意见。保持正常点击速度，覆盖先打开消息列表和旧筛选结果晚返回两种顺序。
- 修改告警条件或异常波动判断时回归 AlertConditionsTest、MonitorCodecTest、SeriesAnalyticsTest、MonitorApiTest、monitor.test.ts 和 `@alert-conditions`。单条件规则的存储格式不得改变，异常判断只能复用 SeriesAnalytics。告警的自动分析另跑 AlertAnalysisTest、AgentServiceTest 和 `@alert-analysis`：以收件人权限运行，审查未通过不得附结论，业务事件只能写「同期发生，待核实」，分析失败不得影响告警发送。修改异常跟踪时另跑 AlertIncidentTest 和 AlertReplayTest：没有数据或无法判断不算恢复，收件人只能处理自己的异常。
- **文档同步**：每次新增、修改或重构功能/设计系统后，同步核查并更新 `DESIGN.md`、`AGENTS.md`、`docs/design/` 及 `README.md`，避免文档与代码漂移。

修改质量检查版本与覆盖时回归 QualityAssessmentTest、QualityApiTest、QualityServiceTest 和 SharedResultsApiTest。缓存命中也要重新核对覆盖，未完成检查不能沿用上次失败状态作为本次结论。业务对象目录改动回归 OntologyValidatorTest、OntologySnapshotTest、OntologyApiTest、ApiContractTest、ontology.test.ts 和 @business-object。新类型按租户归属，已发布的引用固定版本，审批与提交分离。目录校验不得扫描业务行。

W7 与 W8 变更同时核对 ReconciliationTest、ReconciliationApiTest、ReportDownloadApiTest、RelationBindingTest、OntologyApiTest、@quality-coverage、@answer-quality、@business-object。练习报告不得写入自动化准入。历史关系的 AS_OF 参数必须按方言绑定，隐私字段与重复键不得进入验证输出。数据校验与只读试编译分离。

调整指标目录时回归 metrics.test.ts、@metric-catalog、@metric-access、@steward 和 @phase-three。先按权限和筛选确定结果再分页，语义检索保留服务端排序。验证切换视图、窄屏预览和返回目录后的定位，不能将待审版本当作已生效口径。

修改[问数运行诊断](docs/design/observability-p0.md)时联跑 OperationContextTest、OperationTest、DiagnosticApiTest、MonitoringSecurityTest、TenantIsolationTest、OperationStagesTest、QueryMeasurementsTest、ModelUsageFailureTest、diagnostics.test.ts、DeliveryMarker.test.tsx 与 @diagnostics。保留原会话权限和事件序号，回执不得覆盖终态或挤占提问配额。指标只允许固定维度，禁用业务身份直接抓取。修改告警时在 deploy/observability 运行 promtool check rules alerts.yml 和 promtool test rules alerts.test.yml。

修改[运行总览、模型估价、数据健康与交付诊断](docs/design/observability-p1.md)时回归 OperationDeskTest、OperationAnalyticsTest、ModelOperationsApiTest、DataHealthApiTest、ReconciliationApiTest、TaskDeliveryTest、ReportPushApiTest、ApiContractTest 和 @operation-desk。保留 @diagnostics 查号和回执回归。估价按调用时点关联历史单价，缺证据留未知；复核不能推断原始问句或写准入。观察调度与重试不得重发，使用回环模型和本地收件替身。

修改[持续运营](docs/design/observability-p2.md)时回归 QuestionTraceTest、OperationContextTest、ModelUsageFailureTest、BudgetApiTest、FairQueriesTest、ResourceApiTest、OperationDeskTest、ApiContractTest、@observability-p2 与 P0/P1 诊断场景。断开追踪接收器时仍应完成问数并显示观测损失。预算按每次真实尝试独立预留，未经授权不得自动回退。按元库共享调度上限，不能在仓库查询返回前提前归还名额。发布配对运行 python -B -m unittest discover -s scripts/observability，材料、实测结果和密钥放在仓库外，不得把演练登记为正式准入。

## 数据源连接

修改[整库建模 P1](docs/design/database-modeling-p1.md)时联跑 DatabasePlannerTest、ModelingPlanApiTest、AutoModelerTest、AutoModelApiTest、ModelingServiceTest、ApiContractTest、modelingPlans.test.ts、PlanReview.test.tsx、@modeling-plans、@auto-model、@business-object 与数据集建模场景。只读目录不得读取业务行。有限验键须限定表集、预算与授权，未完成不认定唯一。草稿与单项成功进度一起提交，取消后等待在途调用结束，不得覆盖已有模型或自动发布。新业务首测与已知材料复测分别计分。

修改数据源目录时回归 sourceCatalog.test.ts、datasource.test.ts、DataSourceApiTest、SyncServiceTest、@source-catalog、@datasource-detail、@datasource-upkeep、@snapshot-refresh 及数据源无障碍场景。跨页和切换布局按数据源标识定位。外部快照按连接器分组，异常按数据源去重，未测试不计入失败。同步状态只读已记录的元数据，不能在浏览列表时发起连接测试、同步或业务行预览。

修改数据集目录时回归 datasetCatalog.test.ts、@dataset-catalog、@freshness、@business-object 和数据集建模场景。与指标目录共用的分页或切换组件另跑 @metric-catalog 和两个目录的无障碍场景。先按来源标识及其他条件筛选，再分页。选中数据集只读取模型与已有检查结果，不自动预览业务行。未发布的草稿、加载失败的模型不得沿用同名模型的时效或质量结果。

修改数据源删除确认时回归 `@datasource-connection`、`@datasource-upkeep` 和 `@snapshot-refresh`，核对引用提示和确认删除后的列表。

修改数据源详情、跨表搜索或同步入口时，回归 ColumnSearchTest、DataSourceApiTest、ApiContractTest、`@datasource-detail`、`@datasource-upkeep` 和 `@freshness`。检索只用当前租户已同步的元数据，先筛选后分页。选表和定位字段均不得自动预览，切表需隔离晚返回的字段与预览。

修改 JDBC 连接、会话或目录策略时，按协议在 `JdbcAdapter` 中选择实现，同步和实时键校验须共用目录策略。回归 `JdbcAdapterTest`、`JdbcUrlsTest`、`ConnectionTesterTest` 及下述直连场景。

修改数据源连接、连接池或预览脱敏时，回归 `DataSourceServiceTest`、`ConnectionPoolsTest`、`PreviewMasksTest`、`DataSourceApiTest` 和 E2E 的数据源场景。已保存的密码只能发往原主机、端口和用户名。取连接池必须经 `DataSourceService.pool`，替换下来的连接池交给 `PoolRetirer` 关闭，不得直接 `close`。修改时间字段的编译规则时回归 `TimestampFieldTest` 和 `CompilerSnapshotTest`。修改对比方式时另跑 `TimeResolverTest`、`FollowUpTest`、`DashboardRulesTest` 和 `AnalysisServiceTest`；`dod`、`wow`、`mom`、`yoy` 的含义不得改变，滚动周期的默认环比为 `pop`（上一个等长周期）。修改节假日或工作日时回归 HolidayCalendarTest、HolidayQuestionTest、HolidayApiTest、holidays.test.ts 和 `@holidays`；节假日安排按租户导入，缺少年份时必须先澄清，不得推测日期。

修改 SQL Server、ClickHouse 或 Oracle 直连、SQL 方言或网关写法时，另查 `ClickHouseDriverTest`、`VendorDriversTest`、`SystemCatalogTest`、`DialectTest`、`SqlGatewayTest`、`SqlDatasetInspectorTest`、`CalcSqlTest` 和 `DirectSourcesTest`（需要 Docker，由 CI 运行）。另跑 `DialectContractTest`、`GatewayDialectsTest`、`CompilerSnapshotTest` 和 `RealDatabaseTest`（需要 Docker）。方言名和别名统一经 `DialectId` 解析，未知名称不得默认使用 H2。原有方言的快照不得随之改变。网关写出的文本常量必须按目标库转义反斜杠。Oracle 驱动只能由部署方安装，不得加入仓库或依赖；真实 Oracle 用 `OracleLiveTest` 手动验证。限制和原因见[直连说明](docs/design/direct-sources.md)。

## 文件导入与经营周报

变更上传附件、字段面板或自动求和建议时，同时回归 FieldInferenceTest、AutoModelApiTest、useFileAttachment.test.tsx 和 @models。检查单表直接问、多工作表与单价歧义先确认、旧口径回放、手机抽屉和研报恢复。调整临时文件不覆盖原配置，不得从已清空的列恢复数据。

修改[问数框上传文件](docs/design/question-files.md)时，联跑 QuestionFileApiTest、FileParserTest、ApiContractTest、QuestionGateTest、AgentApiTest、TimeResolverTest、CompilerSnapshotTest、questionFiles.test.ts、useQuestionFile.test.tsx、@chat-upload、@file-breakdown 和 @question-conflict。核对无日期表与旧数据整表统计、时间条件、跨用户隔离、过期与删除后的历史回放。临时文件只绑定本人问数，不进入企业目录，不能与其他数据混选或失败后扩大范围。

涉及文件源、周报或语义发布时，回归 `DatasetApiTest`、`OperationsTest` 和 E2E 的 `@operations` 场景。测试使用隔离元数据库和本地 SMTP 替身，避免连接真实收件人。

修改外部快照的分页或增量合并时回归 SnapshotPagesTest、SnapshotMergeTest、MergedSnapshotApiTest、SnapshotRefreshApiTest 和 @snapshot-refresh：不得保存部分数据，不得访问响应中给出的地址，主键为空或重复时必须失败。

修改更新时效或就绪判断时回归 FreshnessRuleTest、FreshnessProbeTest、FreshnessServiceTest、MonitorReadinessTest、ModelingServiceTest、DelayImpactApiTest、freshness.test.ts 和 @freshness。`T+N HH:MM` 的含义不得改变，缺少信息时视为就绪。修改数据质量检查时另跑 QualityServiceTest、QualityApiTest 和 quality.test.ts：只在库内计数，不得取出字段值，通知按连续未通过去重。

修改元数据同步、连接检查或文件导入与版本恢复时，回归 SyncServiceTest、SourceUpkeepApiTest、DataSourceServiceTest、DataSourceApiTest、FileParserTest、DatasetApiTest、SnapshotRefreshApiTest 和 @datasource-upkeep。手动与定时同步共用 `SyncService`，不得绕过影响检查；通知按连续失败去重，不转述数据库原始报错。

修改归因计划或问数数据集选择逻辑时，回归 AgentServiceTest、AgentApiTest、PhaseThreeApiTest、@auto-analysis、@plan-isolation 和 @attribution-alert。核对工作台自动执行、主动停止、调整维度后的独立回放、变化不显著时提前结束和无指标数据集。归因工具的时间范围统一由 `ToolCall.range` 还原，相对时间和起止日期只能保留一种，滚动周期缺少 N 时必须报错，不得按 1 计算。新增带数字的分析工具时，证据须填写 `Evidence.period`，供审查核对日期；含贡献度的证据还须在 `ToolOutput.SHAPE` 中说明结构，审查自行重算，不得传入计算结果。修改审查或归因结论时回归 ReviewAgentTest、StructureReviewTest、ReviewsTest 和 AttributionGraphTest：错误归因在图谱开关任何模式下都必须为 0，结构说明不得进入会话事件，告警的自动分析不受 `BI_REVIEW_STRUCTURE` 影响。对比期检查统一使用 `Baseline`，缺数据时不得输出变化率结论，修改时回归 BaselineTest 和 @rolling-compare。修改维度拆解或逐层定位时另跑 DrilldownTest 和 LayeredDrillTest：拆解须经 `QueryService.page` 读取全部取值，不得用预览行计算贡献度，超过 200 个取值时不得给出变化最大的取值；逐层定位只用于可加指标，最多三层，不得据此判定原因。MCP 的 plan_attribution 仍只生成待确认计划。

修改结果缓存、暂存结果或 CSV 导出时，回归 `SharedResultsTest` 和 `SharedResultsApiTest`。缓存命中后用 `ResultStore.share` 为当前用户登记结果，不得放宽 `ResultStore.get` 的所有者校验。

调整行列权限、指标可见性和文件建模时，核查 `DatasetPolicyTest`、`RowRuleComparisonTest`、`ExportAccessApiTest`、`AgentServiceTest`、`DatasetApiTest`、`MetricApiTest` 及浏览器场景 `@metric-access`。

问数分组、同名维度或计划确认相关改动可使用 `@file-breakdown` 和 `@weekly-confirm` 回归。测试包含两种文件格式、同名维度追问、自动周报与历史回放。

修改模型接入、计划恢复、周报复核和文件更新时，回归 CompatibleLlmClientTest、QuestionParserTest、FollowUpTest、AgentServiceTest、OperationsTest、GovernanceApiTest、DatasetApiTest 和 @operations。模型与邮件使用本地替身，定时刷新使用测试临时目录。

修改单表识别（`TableIntent`、`TableTarget`、`TableNames`、`TableUnread`）时，另跑 TableWordingTest、TabularQuestionTest 和 PinnedDatasetTest：没有用到的词必须追问，不得忽略；用来筛选的列不得当作计数对象；名称对应多个取值时不得替用户选。公开 TableQA 题只检查有没有退步，错误执行不得增加。`bi_question_unclear_total` 只记原因码。

修改问数解析、澄清、候选召回或模型提示词时，运行 ConditionsTest、CalculationsTest、RatioTest、UnsupportedConditionsTest、TabularQuestionTest 和 QuestionEvaluationTest，对比 `backend/bi-app/target/question-eval/rules.md` 的正确率和错误执行率。统一回归集共 428 题。按变化排名、两个指标的变化条件和后 N% 另跑 ChangeRankTest 和 `@change-rank`。两个指标相除时另跑 `@question-ratio`，已发布的同公式指标优先于临时计算。修改计量词、指标绑定或模型补全时，核对 92 道专项题中 60 道澄清和 32 道正常问法，并回归 `@metric-requirements`。模型补全另用固定回复检查无关指标、分组与筛选。题集按业务含义标注，不得为了通过测试改动期望，规则见 [问数评测集](./docs/design/question-evaluation.md) 与 [单表问数](./docs/design/single-table-qa.md)。

修改多语言规则证据或语义 IR 时，回归 QuestionRouteBaselineTest、PlanVerifierTest、QuestionEvaluationTest，分别检查默认路径和 `-Dbi.eval.nlu=true` 的离线报告。按[基线和规则 IR 对照](docs/design/multilingual-nlu-baseline.md)比较逐题摘要，禁止以候选查询反推原文要求。独立验收题和逐题成绩保留在仓库外。

修改[多语言意图分流](docs/design/multilingual-intent.md)时另跑 IntentPilotTest、LocalIntentModelTest、NluConfigurationTest、DialogueTest、ProjectionTurnTest、ChoiceReplayTest、AgentApiTest、@dialogue、@models 与 @question-conflict。分别核对关闭、影子和隔离建议模式。不要用分类标签授权执行，影子任务不得读业务行或写会话。训练语料、开发校准和独立验收必须分开。不要提交权重、验收问句或逐题成绩。

修改 [阶段 2.1 离线实验](docs/design/multilingual-intent-21.md)时执行 `python -B -m unittest discover -s scripts/nlu/experiments`。预先锁定候选，封存预测后再联表评分。拒判保留在宏 F1 分母，独立首测和去重后的历史复测分开报告。

修改[阶段 2.2 E5 实验](docs/design/multilingual-intent-22.md)时另跑 `python -B -m unittest discover -s scripts/nlu/e5`。按[运行说明](scripts/nlu/e5/README.md)核对训练包摘要、跨设备开发集一致性、两次预测的共同分母、高分误判和固定覆盖率。拒判不算作正确，零接纳不能作为零风险的证明。

修改[魔搭迁移实验](docs/design/multilingual-modelscope.md)时运行 `python -B -m unittest discover -s scripts/nlu/modelscope`，按[复现说明](scripts/nlu/modelscope/README.md)核对快照摘要和开发集表示。外部数据只读许可范围内的训练分片，禁止执行来源 SQL。按同一题号集合对照加入公开语料前后结果，开发集预选和事后分析分开记录。

修改 [E5-base 中文保持与跨行业实验](docs/design/e5-base-transfer.md)时运行 `python -B -m unittest discover -s scripts/nlu/transfer`。按[实验说明](scripts/nlu/transfer/README.md)先封存所有批次预测，再关联金标。复核每批语言、行业、动作和非动作覆盖，防止重复归一化造成全部拒判。历史题不得用于蒸馏、采样或校准。

修改 [E5-base 蒸馏](docs/design/e5-base-distillation.md)时另跑 `python -B -m unittest discover -s scripts/nlu/distill` 和 `python -B -m unittest discover -s scripts/nlu/distill/tools`。按[复验步骤](scripts/nlu/distill/README.md)分开记录预选首测、追加复核和独立新题。核对原始高分错误、接纳错误、覆盖率和历史逐题回退。复核不得改写首选或重新接纳拒判。计时须在相同输入上轮换顺序，核对单条与批量结果。

修改临时计算（ProjectedMeasure、SpokenCalculations）时回归 ProjectedMeasureTest、SpokenQueryTest、QueryExecutionTest、TimeResolverTest 和 CompilerSnapshotTest，核实空值、有效分母、条件聚合、行权限和缓存隔离。

修改口语首问（SpokenQuery、SpokenMetrics）时另跑 SpokenQueryTest、DatasetChoiceTest、DatasetChoiceApiTest、PinnedDatasetTest 与 @dataset-choice。核对未识别条件、并列要求、来源和分组歧义、空值以及用户可见取值。固定题集保持不变，分别记录开关两侧的错误执行和原正确题回退。

修改跨入口口径时回归 DashboardReuseTest、DashboardRulesTest、DashboardCodecTest、queryReuse.test.ts、@query-reuse 和 @chat-actions。目标版本与进度接口回归 GoalImportTest、GoalTimelineTest、GoalPlansTest、GoalMigrationTest、GoalProgressTest、GoalActualsTest、GoalApiTest 和 ApiContractTest。授权实绩统一使用精确聚合，未证明水位时不得给出自动评价。问数旅程按 [W7.7](docs/design/w77-implementation.md) 在仓库外保留题目与运行证据。

修改预检与投影追问时回归 ReuseApiTest、ProjectionTurnTest、@query-reuse。修改目标问数、目标目录和版本对照时，另跑 GoalQuestionTest、@goal-versions、@goal-progress、@accounts 与 @phase-four。仅在隔离测试中启用目标试点。新增题集先冻结再首测，首测与回归分开，见 [W7.7 实测说明](docs/design/w77-stage-two.md)。

实施[陌生业务泛化六项 P0](docs/design/generalization-p0.md)时，按[独立验证设计](docs/design/generalization-validation.md)分别验证原始数据辅助建模、人工确认模型问数和完整多轮任务。不得按题号、原句、业务专名、固定数据或测试环境写特判，也不得把保留问法写入初始化、提示词或词义配置。通用规则需有跨域正例、最小反例和缺证据时的安全停止用例。首测材料与逐题成绩留在仓库外。

修改逐行字段比较、按基数换算或多条件追问时，同时回归 BusinessMeasuresTest、ComposedQueryTest、SpokenLanguageTest、QueryParserTest、LineageTraceTest、queryReuse.test.ts、@query-reuse 和 @field-lineage。字段比较的两端都须在当前授权模型中绑定；不能通过拼接原始输入、退回常量比较或只保留分子得到答案。验证时额外核对实际澄清文案，不能只依赖原句回显。

修改汇总差额、集合计数或空值判断时，另查 SpokenCompositionTest、BusinessMeasuresTest 与 ComposedQueryTest。分组后的差额占比须同时核对数值、单位、摘要、图表和追问排序列。空值与零分开测试，取值集合按当前权限查验。自动建模的人次与人数回归 AutoModelApiTest。复核评分时区分基础指标和实际派生列，保留原判定。
修改成对筛选、排名复述或共同范围比例时，核查 BusinessMeasuresTest、SpokenCompositionTest、SpokenLanguageTest、DatasetChoiceApiTest 和 @dataset-choice。配对失败不得退回各列独立多选。文件单位识别另查 AutoModelApiTest，原始表头建模与补充字段说明后的结果必须分开报告。

修改实体查找、比例、连续变化、「或」条件、单条记录条件、明细追问或关联推荐时，回归 UnfamiliarBusinessTest、CompoundQuestionsTest、EntityNamesTest、BusinessNamesTest、AutoModelerTest、CalculationExecutionTest 和 alertFromAnswer.test.ts。`holdout.txt`、`retest.txt` 及其业务库已冻结，不得按结果修改。新增业务另建题集，运行前记录摘要，首次成绩单独记录。自动选数据集（`DatasetPicker`、`DatasetChoices`）另跑 DatasetChoiceTest、DatasetChoiceApiTest、TenantIsolationTest、datasetChoice.test.ts 和 @dataset-choice：错误执行必须为 0，影子模式须保留原回复，`datasets/holdout.txt` 与 `school.sql` 已冻结。限定一份数据的问数另跑 PinnedDatasetTest 和 TabularQuestionTest，`tables/holdout.txt` 与 `library.sql` 已冻结。单表识别的结果只有在 `TableFollowUp` 能完整还原条件时才可追问。维度取值只能经 `QueryService.values` 按提问人权限读取。见[陌生业务库问数](docs/design/unfamiliar-business.md)。

修改自动化准入（`AutomationAdmissions`、`AutomationEvidence`、`AnalysisRatings`）时，回归 AutomationApiTest、BinomialTest、DatasetChoiceApiTest、MonitorApiTest、AlertAnalysisTest、automation.test.ts、@dataset-choice 和 @alert-analysis：证据和状态按租户隔离，不得保存问句、数据集名称或题目；启用必须由管理员确认，自动退回只能切回观察；同一套材料只接受首次成绩；影子判断与用户选择不一致时，不论是否得到回答都须计入；评价只限收件人本人。

修改盲测评分、运行脚本或出题模板（`scripts/p4`）时，运行 `python -B -m unittest discover -s scripts/p4` 和 `scripts/p4/tableqa`。数字不对必须记为错误执行，拿不准的记为待复核，不得计为正确。题目、答案和成绩不得入库。见[真实业务盲测](docs/design/business-blind-validation.md)。

大模型管理和问数切换回归 ModelApiTest、models.test.ts 及 @models。浏览器测试在回环地址启动临时兼容接口，禁止使用真实供应商密钥或外部模型服务。修改会话事件推送或订阅清理时同时回归 SessionStreamTest、OperationsTest 和 AgentApiTest，核对旧连接中途断开时新连接仍能收到连续事件，实时回答和历史回放一致。

修改业务词义后台时另跑 HintRuntimeTest、HintGovernanceApiTest、ApiContractTest、`@hint-runtime` 和 `@hint-governance`，核对在线切换、版本冲突、跨租户隔离、反馈改评、会话删除及 `tenant-active.md`、`tenant-restored.md`。模式回退只切换租户设置，恢复映射仍须新提案和双人审批。

修改业务词义建议时回归 HintResolverTest、QuestionEvaluationTest、`@hints` 和 `@metric-access`。同时核对 `rules.md`、`literal.md`、`ontology.md`、`changes.txt` 和 `hints.md`。组合召回另查 `transfer-oov`、`novel` 与 `holdout`，核对词表未命中、真实点选、反例和逐题回退。影子模式须保留原回复。冻结题集及摘要禁止按结果修改，新增问法独立标注。运行方法见[业务词义评测](docs/design/ontology-evaluation.md)。

修改看板取数、行数上限或结果缓存时，回归 DashboardRowsTest、DashboardApiTest、MonitorServiceTest、dashboard.test.ts 和 @dashboard-rows。看板按组件上限取整页数据，问数预览行数保持不变。

第二阶段回归包括 DashboardCodecTest、DashboardCalculationsTest、PhaseTwoApiTest、MetricApiTest、canvas.test.ts 与浏览器 @phase-two。看板计算字段只能从分析带入，统一由 AnalysisCalculations 按查看人权限计算整页数据，不得读取预览行或结果缓存。验证交叉表比率小计时按原口径重算，修改交叉表另跑 DashboardPivotTest 和 MonitorServiceTest：页面 `pivotMatrix` 与后端 `PivotTable` 的行列必须一致，脱敏维度不得排成交叉表。修改计算字段的图表时另跑 calculationCharts.test.ts，前端 `calculationProblem` 与后端 `WidgetCalculations` 的条件必须一致。修改下钻或看板跳转时另跑 DashboardEnhancementsTest、dashboardView.test.ts、dashboardJump.test.ts 和 `viewer-tools.feature`：可下钻的维度只能由服务端按查看人权限给出，查看人打不开的目标看板不得透露名称，没有带入的筛选必须说明。定时发布使用隔离元数据库和测试时钟。

看板发布、草稿或版本历史相关改动回归 DashboardVersionsTest、DashboardVersionApiTest、DashboardVersionMigrationTest 和 @dashboard-versions。历史内容须原样保存（含计算字段），恢复只能写入草稿，不得直接改变已发布内容。`QueryParser` 须继续接受旧协议名 `sq/1`，否则升级前保存的看板无法打开。

第三阶段回归 PhaseThreeApiTest、SeriesAnalyticsTest、intelligence.test.ts 和 @phase-three。默认浏览器套件直接验证 Java 预测、异常检测和置换检验。使用已启用 pgvector 和 Neo4j 的隔离环境时，按 docs/design/intelligence.md 设置 E2E_BI_GRAPH。不要把真实密钥、索引数据或容器卷加入仓库。

持续进化相关改动回归 LearningApiTest、QuestionApiTest、QuestionServiceTest、HintGovernanceApiTest、QuestionEvaluationTest、ApiContractTest、learning.test.ts、@learning、@hint-governance 和 @verified-question。仅显式授权的脱敏短语可以生成提案。不得把会话原文、评论或业务行复制进信号、候选、审计或外部索引；验收会话不得参与候选生成。见[持续进化](docs/design/continuous-learning.md)。

业务概念治理改动回归 HintGovernanceApiTest、ApiContractTest、HintResolverTest、QuestionEvaluationTest、hints.test.ts、@hint-governance、@hints 和 @metric-access。审批须与提交分离，回放只试编译，恢复只能形成新提案。不得用管理页例题代替独立问数验证。见[概念治理](docs/design/hint-governance.md)。

自动建模回归 AutoModelerTest、AutoModelApiTest、ModelingServiceTest、DataSourceServiceTest、DatasetApiTest、ApiContractTest、modelAdvice.test.ts、@auto-model 和数据集发布场景。建议只进草稿，自动关联在采用和发布时都要复核；不得返回重复键原值。真实 PostgreSQL 仅在独立测试库运行，复现说明见[自动建模](docs/design/auto-modeling.md)。

修改图谱辅助问数、`CatalogGraph` 或 `Discovery` 的候选时，回归 GraphAssistTest、QuestionEvaluationTest（核对 `graph.md`）、PhaseThreeApiTest、@graph-assist、@hints 和 @metric-access。问句还有没读懂的话时，图谱只能删减原选项，不得新增或提前。影子模式须保留原回复，`graph-questions.txt` 不得按结果修改。见[图谱辅助问数](docs/design/graph-assist.md)。

修改图谱辅助归因、事件召回、指标构成或报告结论时，回归 AttributionGraphTest（核对 `attribution-eval.md`）、AgentServiceTest、MetricExpressionTest、AgentApiTest、OperationsTest、@graph-attribution、@auto-analysis、@plan-isolation 和 @attribution-alert。错误归因必须为 0，`AttributionCases` 的标注不得按结果修改。构成是算术关系，组成指标的事件只能写成待验证线索。生成计划和召回事件都经 `EventMatcher`，不得透露用户看不到的事件。见[图谱辅助归因](docs/design/graph-attribution.md)。

修改向量语义建议时回归 SemanticHintIndexTest、HintResolverTest、QuestionEvaluationTest 和 @hints。真实向量对照只用隔离 H2 与本机回环服务，按[向量联合评测](docs/design/vector-hints.md)运行 @vector-hints 和核对 dense.md。

修改向量模型时回归 EmbeddingApiTest、PhaseThreeApiTest、ModelApiTest 和 @embedding。常规浏览器回归用本地替身。真实服务联调使用隔离元数据库和演示目录，核对返回维度、实际检索引擎和访问范围。

第四阶段回归 PhaseFourApiTest、SnapshotRefreshApiTest、EnterpriseTest、PermissionApiTest、OperationsTest、enterprise.test.ts 和 @phase-four。企业推送使用本地接收器，外部驱动按类型隔离，凭据及业务快照不得入库。

修改周报投递渠道、发件箱或周报全文访问时，回归 ReportPushApiTest、ReportRecipientApiTest、EnterpriseTest、OperationsTest、ReportSchedulerTest、reports.test.ts、@report-push、@report-recipient 和 @report-period。没有记录周期的任务一律按周报处理。企业消息不得包含摘要以外的周报内容。按创建者权限生成的全文只对创建者、同租户管理员和任务的接收人开放。按收件人权限生成的全文只对本人和同租户管理员开放，运行记录、复核列表和错误提示不得向创建者透露收件人的数据。共用机器人只发提醒和链接。

数据集「影响分析」按全部可见资产统计，先筛选再分页。关系图按服务端核验的整条路径追踪，不得从文字还原依赖、跨版本合并或拼接不同图表的订阅。回归 impactGraph.test.ts。修改共用 GraphRelations 时同时回归字段血缘与影响分析。当前引用传版本 0，草稿变更传已保存版本。企业数据血缘另跑 @lineage-center、@freshness、@operations、@datasource-upkeep 和 @dashboard-versions。全局目录和图必须按当前租户及资产权限生成，按版本与订阅图表限定路径。物理绑定只在本地处理。影响分析回归 ImpactApiTest、ImpactPathsTest、impact.test.ts、@impact 及数据集发布场景。真实图服务使用专用回环 Neo4j，按 docs/design/impact.md 启用缺边恢复与 ImpactScaleTest 对照测试。图谱不得包含原始查询、收件人或用户属性。试编译不得发布、取数或投递。

调整口径治理总览与分栏评审时，回归 steward.test.ts、@steward、@settlement、@verified-question、@hint-governance、@dataset-choice、@holidays 和 @impact。沉淀和评审只按口径版本标识关联；保留沉淀记录及回滚入口，审批沿用 Progress、ReviewPanel 和提案回放校验。加载失败不得显示全部处理完毕。

已验证问句、差评修正或口径沉淀卡片相关改动回归 VerifiedQuestionServiceTest、VerifiedQuestionApiTest、EvolutionServiceTest、SettlementCardApiTest、GovernanceApiTest、SemanticModelTest、verified.test.ts、@settlement 和 @verified-question。沉淀卡片的口径修改只能经 `CaliberReviews` 提交指标评审，不得由确认人自行启用；待评审内容与卡片描述不一致时，不得从卡片批准。卡片可保留触发它的那句原话，仅本租户管理员可见，会话删除后必须清空，不得复制到信号、候选、审计或外部索引。口径回放须用 `QueryService.allRows` 按全部行求和，不得用预览行，取不完的问句不得参与对比。读取已验证问句须经 `SemanticModel.verifiedQueries(tenant)`，问句文本不得出现在其他租户的目录、回放、影响分析、错误提示或审计中。

从回答设为告警、报告下载或会话搜索相关改动回归 ReportMarkdownTest、ReportDownloadApiTest、SessionSearchApiTest、alertFromAnswer.test.ts 和 @chat-actions。告警表达不了的条件必须列给用户，不得静默丢弃。报告文件由服务端按下载人当前权限生成，没有 SQL 查看权限时不得出现 SQL 和物理表名。会话搜索只返回本人、本租户的会话。

修改侧栏会话搜索时另跑 Sidebar.test.tsx。清空后保留焦点与当前会话，重输同一关键词或收到晚到的响应不能回显旧结果。手机导航中有搜索词时 Esc 先清空再关闭抽屉。

问数意图分流、目录卡片、会话事件顺序或上下文相关改动回归 DialogueTest、SessionStreamTest、QuestionParserTest、ModelApiTest、QuestionEvaluationTest、workspace.test.ts 与 @dialogue。普通对话和元数据咨询只产生 dialogue 回复，不得执行查询。混合请求只结束一次。回放与实时事件必须按连续序号合并。检查连续回车只发送一次、口径建议卡不重启上一轮、点击指标保留草稿。目录及推荐均在当前权限和限定数据范围内生成。详见 [问数对话分流](docs/design/dialogue-routing.md)。

账号、登录或单点登录相关改动回归 AuthLoginApiTest、AccountApiTest、LoginGuardTest、LoginAddressTest、SsoApiTest、StaffosAuthenticationFilterTest、accounts.test.ts、sso.test.ts、api.test.ts 与 @accounts。登录失败提示不得透露账号是否存在。停用账号、重置密码须立即使已有会话失效。临时密码只返回一次，不得写入审计或日志（首次启动自动生成的 admin 密码除外）。身份系统只用回环地址上的替身。详见[账号与登录](docs/design/accounts-and-sign-in.md)。

修改语义模型读取、数据集或指标发布、口径评审、可见性判断时，回归 TenantIsolationTest、TenantViewTest、TenantOwnershipTest、ArchitectureTest、ModelingServiceTest、MetricServiceTest、SharedResultsApiTest 和 @metric-access。为用户执行的代码须经 `SemanticRepository.current(scope)` 或 `forTenant` 读取语义模型，不得用无参 `current()`；管理员角色不得跨租户。标识冲突、引用检查和错误提示不得带出其他租户的名称。新增语义对象时同时确定归属。修改指标试算（`Replayer`）时另跑 MetricApiTest、ReplayTable.test.tsx 和 metrics.test.ts：按维度拆分须在一条 `QueryService.allRows` 查询里算出新旧口径，由数据库按原值配对，不得用预览行，也不得按显示名称配对或合并（脱敏后不同取值可能同名），省略或截断时必须注明，升级前保存的试算仍须能读取。见[租户归属](docs/design/tenant-ownership.md)。

修改[字段血缘](docs/design/field-lineage.md)时回归 LineageTraceTest、CalcSqlTest、QueryApiTest、ApiContractTest、fieldGraph.test.ts 和 @field-lineage。按编译绑定建立依赖，禁止从展示文本推断。无 SQL 查看权限时服务端须移除物理表列、表达式、关联条件和绑定参数。

修改按需召回上下文包（`SemanticQueryContextPacker`）、五层评测诊断（`EvaluationDiagnosis`）、生产 SQL 规则抽取与采纳（`QueryRuleExtractor` / `RuleValidationGate` / `CaseExpressionWriter` / `MetricRuleReader` / `RuleAdoption`）、脱敏值域画像（`FieldValueProfiler` / `OntologyEnrichmentService`）、`SemanticQueryDifference` 编辑反馈飞轮时，回归 `SemanticQueryContextPackerTest`、`EvaluationDiagnosisTest`、`QueryRuleExtractorTest`、`CaseExpressionWriterTest`、`FieldValueProfilerTest`、`SemanticQueryDifferenceTest`、`CaliberTimelineTest`、`OntologyEnrichmentApiTest`、`RuleAdoptionApiTest`、`CompilerSnapshotTest`、`ApiContractTest`、`QuestionEvaluationTest`、`@sql-rules` 与 `@query-diff`。敏感列（密级 ≥ 2 或 PII 命名）禁止取样原值，规则抽取不得执行 SQL，采纳的规则须能编译和发布，无法等价改写的写法必须拒绝，采纳的指标必须带上原 SQL 的全部过滤条件和关联、取数与原 SQL 一致，已发布的指标不得从采纳入口修改，编辑差异不得保存原始问句或过滤字面值，已验证问句示例须经 `SemanticModel.verifiedQueries(tenant)` 读取。见[本体增强](docs/design/ontology-enrichment.md)。

修改口径生效日期或分段底表（`CaliberTimeline`、`BaseTables`、`TableFamily`、`SegmentChecks`）时，回归 CaliberTimelineTest、TableFamilyTest、CaliberDatesTest、SegmentedTablesTest、DateSwitchApiTest、CompilerSnapshotTest、MetricServiceTest、ModelingServiceTest、LineageTraceTest、SyncServiceTest、FreshnessProbeTest、dataset.test.ts、metrics.test.ts、@date-switch 和 @metric-access。口径生效日期只用于提示，不得改变取数，也不得与计划生效时间混用。没有日期的旧版本不得猜测日期。分段日期重叠、留空或缺列必须阻止发布，查询日期缺少底表时必须拒绝，不得少算。读取底表须经 `Dataset.baseTables` 或 `CaliberTimeline.baseSource`，未配置分段时编译快照不得变化。见[口径生效日期](docs/design/metric-management.md#55-口径生效日期)和[按日期切换底表](docs/design/dataset-modeling.md#59-按日期切换底表)。
