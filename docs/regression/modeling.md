# 建模、指标与血缘

自动建模、数据集与指标目录、业务对象、口径生效日期、字段血缘和影响分析。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 自动建模

自动建模回归 AutoModelerTest、AutoModelApiTest、ModelingServiceTest、DataSourceServiceTest、DatasetApiTest、ApiContractTest、modelAdvice.test.ts、@auto-model 和数据集发布场景。建议只进草稿，自动关联在采用和发布时都要复核；不得返回重复键原值。真实 PostgreSQL 仅在独立测试库运行，复现说明见[自动建模](../design/auto-modeling.md)。

## 整库建模 P1

修改[整库建模 P1](../design/database-modeling-p1.md)时联跑 DatabasePlannerTest、ModelingPlanApiTest、AutoModelerTest、AutoModelApiTest、ModelingServiceTest、ApiContractTest、modelingPlans.test.ts、PlanReview.test.tsx、@modeling-plans、@auto-model、@business-object 与数据集建模场景。只读目录不得读取业务行。有限验键须限定表集、预算与授权，未完成不认定唯一。草稿与单项成功进度一起提交，取消后等待在途调用结束，不得覆盖已有模型或自动发布。新业务首测与已知材料复测分别计分。

## 整库模型推断与实体对齐

修改[整库模型推断与实体对齐](../design/semantic-inference.md)时，回归 SemanticInferenceTest、SemanticModelingApiTest、EntityEvidenceTest、ColumnEvidenceTest、SharedDimensionsTest、ModelingPlanApiTest、ModelUsageFailureTest、BusinessMeasuresTest、QuestionEvaluationTest、@modeling-plans、@auto-model、@query-pilots、@models 和 @operation-desk。模型回归用回环替身，独立验收的合成材料和结果放仓库外。核对公开字段范围、关闭零调用、观察不写入、反查失败、原名冲突、复合键配对、角色歧义、发布前凭证失效。确认与恢复不得再次请求生成别名。

## 过滤条件编辑

修改默认过滤或指标条件的编辑控件时，回归 FilterRows.test.tsx 和 BaseFilterCompilerTest。页面上看不见的取值不得留在草稿中。

## 数据集目录

修改数据集目录时回归 datasetCatalog.test.ts、@dataset-catalog、@freshness、@business-object 和数据集建模场景。与指标目录共用的分页或切换组件另跑 @metric-catalog 和两个目录的无障碍场景。先按来源标识及其他条件筛选，再分页。选中数据集只读取模型与已有检查结果，不自动预览业务行。未发布的草稿、加载失败的模型不得沿用同名模型的时效或质量结果。

## 语义工作台

修改语义工作台、逻辑视图面板或语义包面板时，回归 SemanticWorkbench.test.tsx、WorkbenchApiTest、LogicalViewAndYamlApiTest、LogicalViewOwnershipTest、LogicalViewQueryTest、SemanticYamlCodecTest、SemanticDeduplicatorTest 和 @semantic-workbench。加载或检查失败时说明原因并可重试，不得显示为零、空列表或检查通过。没有治理权限时只能查看和导出。逻辑视图标识在发布快照时再核对归属，不得覆盖其他租户的同名视图。语义包导入只让逻辑视图生效，数据集、指标和业务对象的变更仍走草稿与评审。

## 指标目录

调整指标目录时回归 metrics.test.ts、@metric-catalog、@metric-access、@steward 和 @phase-three。先按权限和筛选确定结果再分页，语义检索保留服务端排序。验证切换视图、窄屏预览和返回目录后的定位，不能将待审版本当作已生效口径。

## 口径治理与评审

调整口径治理总览与分栏评审时，回归 steward.test.ts、@steward、@settlement、@verified-question、@hint-governance、@dataset-choice、@holidays 和 @impact。沉淀和评审只按口径版本标识关联；保留沉淀记录及回滚入口，审批沿用 Progress、ReviewPanel 和提案回放校验。加载失败不得显示全部处理完毕。

## 口径生效日期与分段底表

修改口径生效日期或分段底表（`CaliberTimeline`、`BaseTables`、`TableFamily`、`SegmentChecks`）时，回归 CaliberTimelineTest、TableFamilyTest、CaliberDatesTest、SegmentedTablesTest、DateSwitchApiTest、CompilerSnapshotTest、MetricServiceTest、ModelingServiceTest、LineageTraceTest、SyncServiceTest、FreshnessProbeTest、dataset.test.ts、metrics.test.ts、@date-switch 和 @metric-access。口径生效日期只用于提示，不得改变取数，也不得与计划生效时间混用。没有日期的旧版本不得猜测日期。分段日期重叠、留空或缺列必须阻止发布，查询日期缺少底表时必须拒绝，不得少算。读取底表须经 `Dataset.baseTables` 或 `CaliberTimeline.baseSource`，未配置分段时编译快照不得变化。见[口径生效日期](../design/metric-management.md#55-口径生效日期)和[按日期切换底表](../design/dataset-modeling.md#59-按日期切换底表)。

## 半累加窗口

修改半累加窗口（`NonAdditiveSpec`、`NonAdditiveSql`、`SnapshotDay`）时，回归 NonAdditiveExecutionTest、NonAdditiveTest、CompilerSnapshotTest 和 QueryPeriodsTest。时间范围、行权限、查询筛选和口径过滤都先于取快照。各分组使用自己的最新或最早日期，同一天的多行全部计入。合计按整个区间重新取快照，不得把各周期相加。新增能力须在 NonAdditiveExecutionTest 中执行 SQL 并核对手算数值，只检查 SQL 文本不算覆盖。

口径和数据集新增字段时，先在 RecordCopiesTest 的样例中填值，再回归 MetricCaliberReviewsTest、AttributionGraphTest、ProjectedMeasureTest、RowCostTest 和 metrics.test.ts。复制、沉淀、拆解和表单保存都不得丢字段，不支持的派生须拒绝。过滤值的类型转换由 TypedFilterTest 和 TypedFilterPostgresTest 核对，H2 会自动转换文本，不能代替真实 PostgreSQL。见[半累加窗口](../design/semantic-query-engine.md#35-分支聚合drill-across-与明细路径)。

## W7 与 W8

W7 与 W8 变更同时核对 ReconciliationTest、ReconciliationApiTest、ReportDownloadApiTest、RelationBindingTest、OntologyApiTest、@quality-coverage、@answer-quality、@business-object。练习报告不得写入自动化准入。历史关系的 AS_OF 参数必须按方言绑定，隐私字段与重复键不得进入验证输出。数据校验与只读试编译分离。

## 字段血缘

修改[字段血缘](../design/field-lineage.md)时回归 LineageTraceTest、CalcSqlTest、QueryApiTest、ApiContractTest、fieldGraph.test.ts 和 @field-lineage。按编译绑定建立依赖，禁止从展示文本推断。无 SQL 查看权限时服务端须移除物理表列、表达式、关联条件和绑定参数。

## 影响分析与企业血缘

数据集「影响分析」按全部可见资产统计，先筛选再分页。关系图按服务端核验的整条路径追踪，不得从文字还原依赖、跨版本合并或拼接不同图表的订阅。回归 impactGraph.test.ts。修改共用 GraphRelations 时同时回归字段血缘与影响分析。当前引用传版本 0，草稿变更传已保存版本。企业数据血缘另跑 @lineage-center、@freshness、@operations、@datasource-upkeep 和 @dashboard-versions。全局目录和图必须按当前租户及资产权限生成，按版本与订阅图表限定路径。物理绑定只在本地处理。影响分析回归 ImpactApiTest、ImpactPathsTest、impact.test.ts、@impact 及数据集发布场景。真实图服务使用专用回环 Neo4j，按 docs/design/impact.md 启用缺边恢复与 ImpactScaleTest 对照测试。图谱不得包含原始查询、收件人或用户属性。试编译不得发布、取数或投递。
