# 看板、归因、告警与周报

看板取数与版本、归因与审查、预测、告警订阅、周报投递和自动化准入。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 看板取数与缓存

修改看板取数、行数上限或结果缓存时，回归 DashboardRowsTest、DashboardApiTest、MonitorServiceTest、dashboard.test.ts 和 @dashboard-rows。看板按组件上限取整页数据，问数预览行数保持不变。

## 看板计算、交叉表与下钻

第二阶段回归包括 DashboardCodecTest、DashboardCalculationsTest、PhaseTwoApiTest、MetricApiTest、canvas.test.ts 与浏览器 @phase-two。看板计算字段只能从分析带入，统一由 AnalysisCalculations 按查看人权限计算整页数据，不得读取预览行或结果缓存。验证交叉表比率小计时按原口径重算，修改交叉表另跑 DashboardPivotTest 和 MonitorServiceTest：页面 `pivotMatrix` 与后端 `PivotTable` 的行列必须一致，脱敏维度不得排成交叉表。修改计算字段的图表时另跑 calculationCharts.test.ts，前端 `calculationProblem` 与后端 `WidgetCalculations` 的条件必须一致。修改下钻或看板跳转时另跑 DashboardEnhancementsTest、dashboardView.test.ts、dashboardJump.test.ts 和 `viewer-tools.feature`：可下钻的维度只能由服务端按查看人权限给出，查看人打不开的目标看板不得透露名称，没有带入的筛选必须说明。修改取值操作菜单时另跑 WidgetCard.test.tsx：可展开项在渲染时按最新目录和服务端 `options` 计算，不得保存点击时的结果。浏览器场景发布后要先断言「已发布」再点击取值，编辑态的点击只联动，不出菜单。定时发布使用隔离元数据库和测试时钟。

## 看板发布与版本

看板发布、草稿或版本历史相关改动回归 DashboardVersionsTest、DashboardVersionApiTest、DashboardVersionMigrationTest 和 @dashboard-versions。历史内容须原样保存（含计算字段），恢复只能写入草稿，不得直接改变已发布内容。`QueryParser` 须继续接受旧协议名 `sq/1`，否则升级前保存的看板无法打开。

## 归因计划与审查

完整计算经 `QueryRows.rows()` 读取，取不全时拒绝或给出明确提示。用户指定前 N 名可按指定范围取全。展示分组或窗口、告警逐组判断用 `pageRows()`，保留截断证据。变更这些入口时联跑 QueryRowsTest、ArchitectureTest、EvolutionServiceTest、GoalActualsTest、MetricApiTest、ReconciliationTest 和 DashboardCalculationsTest。用预览入口替换下钻取数时，编译或架构门禁必须失败。

修改归因计划或问数数据集选择逻辑时，回归 AgentServiceTest、AgentApiTest、PhaseThreeApiTest、@auto-analysis、@plan-isolation 和 @attribution-alert。核对工作台自动执行、主动停止、调整维度后的独立回放、变化不显著时提前结束和无指标数据集。归因工具的时间范围统一由 `ToolCall.range` 还原，相对时间和起止日期只能保留一种，滚动周期缺少 N 时必须报错，不得按 1 计算。新增带数字的分析工具时，证据须填写 `Evidence.period`，供审查核对日期；含贡献度的证据还须在 `ToolOutput.SHAPE` 中说明结构，审查自行重算，不得传入计算结果。修改审查或归因结论时回归 ReviewAgentTest、StructureReviewTest、ReviewsTest 和 AttributionGraphTest：错误归因在图谱开关任何模式下都必须为 0，结构说明不得进入会话事件，告警的自动分析不受 `BI_REVIEW_STRUCTURE` 影响。对比期检查统一使用 `Baseline`，缺数据时不得输出变化率结论，修改时回归 BaselineTest 和 @rolling-compare。修改维度拆解或逐层定位时另跑 DrilldownTest 和 LayeredDrillTest：拆解须经 `QueryService.page` 读取全部取值，不得用预览行计算贡献度，超过 200 个取值时不得给出变化最大的取值；逐层定位只用于可加指标，最多三层，不得据此判定原因。MCP 的 plan_attribution 仍只生成待确认计划。

## 图谱辅助归因

修改图谱辅助归因、事件召回、指标构成或报告结论时，回归 AttributionGraphTest（核对 `attribution-eval.md`）、AgentServiceTest、MetricExpressionTest、AgentApiTest、OperationsTest、@graph-attribution、@auto-analysis、@plan-isolation 和 @attribution-alert。错误归因必须为 0，`AttributionCases` 的标注不得按结果修改。构成是算术关系，组成指标的事件只能写成待验证线索。生成计划和召回事件都经 `EventMatcher`，不得透露用户看不到的事件。见[图谱辅助归因](../design/graph-attribution.md)。

## 预测、异常检测与置换检验

第三阶段回归 PhaseThreeApiTest、SeriesAnalyticsTest、intelligence.test.ts 和 @phase-three。默认浏览器套件直接验证 Java 预测、异常检测和置换检验。使用已启用 pgvector 和 Neo4j 的隔离环境时，按 docs/design/intelligence.md 设置 E2E_BI_GRAPH。不要把真实密钥、索引数据或容器卷加入仓库。

## 消息中心与订阅

修改消息中心、告警或订阅手动运行时回归 `@messages`（含 `@inbox-race` 及订阅告警无障碍场景）。未读筛选回归 `@unread-inbox`，先筛选再取最近 200 条，已读后保留类型和未读筛选。仅展开明细不标记已读，按收件人核对展开后的表格。被驳回的指标变更必须直接展示评审意见。保持正常点击速度，覆盖先打开消息列表和旧筛选结果晚返回两种顺序。

## 告警条件与异常跟踪

修改告警条件或异常波动判断时回归 AlertConditionsTest、MonitorCodecTest、SeriesAnalyticsTest、MonitorApiTest、monitor.test.ts 和 `@alert-conditions`。单条件规则的存储格式不得改变，拆分后读到的每个取值都要判断，不受问数预览行数（`bi.limits.preview-rows`）影响，异常判断只能复用 SeriesAnalytics。告警的自动分析另跑 AlertAnalysisTest、AgentServiceTest 和 `@alert-analysis`：以收件人权限运行，审查未通过不得附结论，业务事件只能写「同期发生，待核实」，分析失败不得影响告警发送。修改异常跟踪时另跑 AlertIncidentTest 和 AlertReplayTest：没有数据或无法判断不算恢复，收件人只能处理自己的异常。

## 周报投递与全文访问

修改周报投递渠道、发件箱或周报全文访问时，回归 ReportPushApiTest、ReportRecipientApiTest、EnterpriseTest、OperationsTest、ReportSchedulerTest、reports.test.ts、@report-push、@report-recipient 和 @report-period。没有记录周期的任务一律按周报处理。企业消息不得包含摘要以外的周报内容。按创建者权限生成的全文只对创建者、同租户管理员和任务的接收人开放。按收件人权限生成的全文只对本人和同租户管理员开放，运行记录、复核列表和错误提示不得向创建者透露收件人的数据。共用机器人只发提醒和链接。

## 企业推送与第四阶段

第四阶段回归 PhaseFourApiTest、SnapshotRefreshApiTest、EnterpriseTest、PermissionApiTest、OperationsTest、enterprise.test.ts 和 @phase-four。企业推送使用本地接收器，外部驱动按类型隔离，凭据及业务快照不得入库。

## 自动化准入

修改自动化准入（`AutomationAdmissions`、`AutomationEvidence`、`AnalysisRatings`）时，回归 AutomationApiTest、BinomialTest、DatasetChoiceApiTest、MonitorApiTest、AlertAnalysisTest、automation.test.ts、@dataset-choice 和 @alert-analysis：证据和状态按租户隔离，不得保存问句、数据集名称或题目；启用必须由管理员确认，自动退回只能切回观察；同一套材料只接受首次成绩；影子判断与用户选择不一致时，不论是否得到回答都须计入；评价只限收件人本人。
