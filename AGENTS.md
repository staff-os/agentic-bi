# AGENTS.md — 智析 BI（agentic-bi）仓库协作与工程指南

本文件为所有在 `bi-platform` 仓库中协作的开发者与 AI Agent 提供全局架构边界、UI 设计规范引用与交付门禁。子模块规范见 [`bi-web/AGENTS.md`](./bi-web/AGENTS.md) 与 [`e2e/AGENTS.md`](./e2e/AGENTS.md)。

## 1. 仓库结构

- `backend/`：Spring Boot 4（Java 21）模块化单体后端（语义层编译 `sq/1`、Apache Calcite、快慢双路径 Agent、隔离审查 `bi-review`、行列级权限引擎）
- `bi-web/`：React 19 + TypeScript + HeroUI v3 + Tailwind CSS v4 + ECharts 6 前端工作台
- `bi-api-contract/`：前后端接口契约
- `e2e/`：Playwright + Cucumber 端到端与 WCAG 2.1 AA 无障碍回归套件
- `docs/`：设计文档（`docs/design/`）与交互原型（`docs/prototypes/`）

## 2. UI 设计系统强制约束

进行任何前端界面开发、样式调整或组件重构前，**必须先阅读**：
1. 根目录 [`DESIGN.md`](./DESIGN.md)：**石墨极简（Monochrome Graphite）** 设计 Token、85/10/5 色彩克制定律、双栏研报架构（Dialogue + Research Artifact）规范。
2. [`bi-web/AGENTS.md`](./bi-web/AGENTS.md)：HeroUI v3 / Tailwind v4 类名防碰撞规则、表单排版 5 条铁律、E2E 语义钩子清单。

**核心红线**：
- 严禁回退为高饱和蓝气泡、多色亮绿「完成」药丸堆砌或无层次灰框布局；一切颜色必须绑定 `src/styles/tokens.css` 语义变量。
- 对话区底部 `Composer` 必须采用零遮挡停靠布局（`shrink-0`），不得浮盖裁切对话正文。
- 所有改动必须完整保留 `docs/design/ui-design-system.md` 第 5 节列出的无障碍角色与 E2E 语义类名。

## 3. 构建与验证门禁

- **前端门禁**（在 `bi-web/` 下执行）：
  ```bash
  npm run check   # prettier + eslint(--max-warnings 0) + tsc + vitest(含 formGuardrails)
  npm run build   # 生产构建校验
  ```
- **后端验证**（如改动 Java 代码）：在 `backend/` 执行 `mvn test` 或对应模块测试。
- **镜像发布与部署**：修改 `.github/workflows/publish-images.yml`、`Dockerfile` 或部署 Compose 时，检查 Actions 语法、Compose 变量展开及前后端版本一致性；保留独立体验 `web` 与平台部署 `web-platform` 的 Nginx 配置区别。运行环境与验证边界见 [镜像发布说明](docs/design/container-publishing.md)。
- 修改消息中心、告警或订阅手动运行时回归 `@inbox-race` 及订阅告警无障碍场景。保持正常点击速度，覆盖先打开消息列表和旧筛选结果晚返回两种顺序。
- 修改告警条件或异常波动判断时回归 AlertConditionsTest、MonitorCodecTest、SeriesAnalyticsTest、MonitorApiTest、monitor.test.ts 和 `@alert-conditions`。单条件规则的存储格式不得改变，异常判断只能复用 SeriesAnalytics。
- **文档同步**：每次新增、修改或重构功能/设计系统后，同步核查并更新 `DESIGN.md`、`AGENTS.md`、`docs/design/` 及 `README.md`，避免文档与代码漂移。

## 文件导入与经营周报

涉及文件源、周报或语义发布时，回归 `DatasetApiTest`、`OperationsTest` 和 E2E 的 `@operations` 场景。测试使用隔离元数据库和本地 SMTP 替身，避免连接真实收件人。

修改归因事件或问数数据集选择逻辑时，使用 `@plan-isolation` 场景核对多轮归因回放、提前终止和无指标数据集的行为。

修改结果缓存、暂存结果或 CSV 导出时，回归 `SharedResultsTest` 和 `SharedResultsApiTest`。缓存命中后用 `ResultStore.share` 为当前用户登记结果，不得放宽 `ResultStore.get` 的所有者校验。

调整行列权限、指标可见性和文件建模时，核查 `DatasetPolicyTest`、`AgentServiceTest`、`DatasetApiTest`、`MetricApiTest` 及浏览器场景 `@metric-access`。

问数分组、同名维度或计划确认相关改动可使用 `@file-breakdown` 和 `@weekly-confirm` 回归。测试包含两种文件格式、同名维度追问、自动周报与历史回放。

修改模型接入、计划恢复、周报复核和文件更新时，回归 CompatibleLlmClientTest、QuestionParserTest、FollowUpTest、AgentServiceTest、OperationsTest、GovernanceApiTest、DatasetApiTest 和 @operations。模型与邮件使用本地替身，定时刷新使用测试临时目录。

修改问数解析、澄清、候选召回或模型提示词时，运行 ConditionsTest、CalculationsTest、UnsupportedConditionsTest 和 QuestionEvaluationTest，对比 `backend/bi-app/target/question-eval/rules.md` 的正确率和错误执行率。题集按业务含义标注，不得为了通过测试改动期望，规则见 [问数评测集](./docs/design/question-evaluation.md)。

大模型管理和问数切换回归 ModelApiTest、models.test.ts 及 @models。浏览器测试在回环地址启动临时兼容接口，禁止使用真实供应商密钥或外部模型服务。

修改看板取数、行数上限或结果缓存时，回归 DashboardRowsTest、DashboardApiTest、MonitorServiceTest、dashboard.test.ts 和 @dashboard-rows。看板按组件上限取整页数据，问数预览行数保持不变。

第二阶段回归包括 DashboardCodecTest、DashboardCalculationsTest、PhaseTwoApiTest、MetricApiTest、canvas.test.ts 与浏览器 @phase-two。看板计算字段只能从分析带入，统一由 AnalysisCalculations 按查看人权限计算整页数据，不得读取预览行或结果缓存。验证交叉表比率小计时按原口径重算，定时发布使用隔离元数据库和测试时钟。

看板发布、草稿或版本历史相关改动回归 DashboardVersionsTest、DashboardVersionApiTest、DashboardVersionMigrationTest 和 @dashboard-versions。历史内容须原样保存（含计算字段），恢复只能写入草稿，不得直接改变已发布内容。

第三阶段回归 PhaseThreeApiTest、SeriesAnalyticsTest、intelligence.test.ts 和 @phase-three。默认浏览器套件直接验证 Java 预测、异常检测和置换检验。使用已启用 pgvector 和 Neo4j 的隔离环境时，按 docs/design/intelligence.md 设置 E2E_BI_GRAPH。不要把真实密钥、索引数据或容器卷加入仓库。

修改向量模型时回归 EmbeddingApiTest、PhaseThreeApiTest、ModelApiTest 和 @embedding。常规浏览器回归用本地替身。真实服务联调使用隔离元数据库和演示目录，核对返回维度、实际检索引擎和访问范围。

第四阶段回归 PhaseFourApiTest、SnapshotRefreshApiTest、EnterpriseTest、PermissionApiTest、OperationsTest、enterprise.test.ts 和 @phase-four。企业推送使用本地接收器，外部驱动按类型隔离，凭据及业务快照不得入库。

修改周报投递渠道、发件箱或周报全文访问时，回归 ReportPushApiTest、EnterpriseTest、OperationsTest、reports.test.ts 和 @report-push。企业消息不得包含摘要以外的周报内容，全文只对创建者、同租户管理员和任务的接收人开放。

影响分析回归 ImpactApiTest、ImpactPathsTest、impact.test.ts、@impact 及数据集发布场景。真实图服务使用专用回环 Neo4j，按 docs/design/impact.md 启用缺边恢复与 ImpactScaleTest 对照测试。图谱不得包含原始查询、收件人或用户属性。试编译不得发布、取数或投递。

已验证问句、差评修正或口径沉淀卡片相关改动回归 VerifiedQuestionServiceTest、VerifiedQuestionApiTest、EvolutionServiceTest、SemanticModelTest、verified.test.ts 和 @verified-question。读取已验证问句须经 `SemanticModel.verifiedQueries(tenant)`，问句文本不得出现在其他租户的目录、回放、影响分析、错误提示或审计中。

从回答设为告警、报告下载或会话搜索相关改动回归 ReportMarkdownTest、ReportDownloadApiTest、SessionSearchApiTest、alertFromAnswer.test.ts 和 @chat-actions。告警表达不了的条件必须列给用户，不得静默丢弃。报告文件由服务端按下载人当前权限生成，没有 SQL 查看权限时不得出现 SQL 和物理表名。会话搜索只返回本人、本租户的会话。

修改沉淀卡片、别名检查或关联键复查时，回归 EvolutionServiceTest、TermConflictsTest、SettlementApiTest、GovernanceApiTest、JoinKeysTest、FreshnessHooksTest、settlement.test.ts 和 @semantic-proposal。别名检查只能解析和试编译，不得取数、写会话或调用外部模型。让已知正确的问题变错的别名不得用理由绕过。口径卡片只能生成指标草稿，不得直接生效。检查结果不得包含其他租户的问句，也不得显示普通提问的内容。

修改业务用词、使用说明或自动建议时，回归 UsageRulesTest、ProposalMinerTest、EvolutionServiceTest、SemanticModelTest、BusinessWordsApiTest、usage.test.ts、@semantic-words 和 @usage-rules。按租户读取用词须经 `SemanticRepository.current(tenant)` 或 `SemanticModel.forTenant(tenant)`，合并后的模型不得用于发布。使用说明不得改变数字，问答、看板、导出和周报必须一致。自动建议只能生成卡片，不得直接生效，卡片中不得出现用户的原问题。

修改业务词解析或空结果说明时，回归 SemanticResolverTest、EmptyAnswersTest、PhaseThreeApiTest、conversation.test.ts 和 @empty-answer。试查必须使用当前用户的权限，每个回答最多 4 次、共 2 秒，不得提示有数据被权限隐藏。含义不唯一的业务词不得按已确定返回。

修改关联推荐、相似表、数据变化检查或说明草稿时，回归 ModelingAssistTest、ColumnKindTest、DatasetAssistApiTest、DatasetApiTest、FieldInferenceTest、datasetAssist.test.ts 和 @modeling-assist。所有建议只能由建模人员确认后写入草稿，不得直接改变已发布内容。生成说明时只能发送表名、字段名和注释，不得发送取值、隐藏字段和疑似个人信息的字段。变化通知不得包含具体取值。
