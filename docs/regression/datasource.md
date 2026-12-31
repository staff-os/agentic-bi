# 数据源、同步与数据质量

数据源目录与连接、SQL 方言、外部快照、文件导入、更新时效和质量检查。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 数据源目录

修改数据源目录时回归 sourceCatalog.test.ts、datasource.test.ts、DataSourceApiTest、SyncServiceTest、@source-catalog、@datasource-detail、@datasource-upkeep、@snapshot-refresh 及数据源无障碍场景。跨页和切换布局按数据源标识定位。外部快照按连接器分组，异常按数据源去重，未测试不计入失败。同步状态只读已记录的元数据，不能在浏览列表时发起连接测试、同步或业务行预览。

## 删除确认

修改数据源删除确认时回归 `@datasource-connection`、`@datasource-upkeep` 和 `@snapshot-refresh`，核对引用提示和确认删除后的列表。

## 详情、跨表搜索与同步入口

修改数据源详情、跨表搜索或同步入口时，回归 ColumnSearchTest、DataSourceApiTest、ApiContractTest、`@datasource-detail`、`@datasource-upkeep` 和 `@freshness`。检索只用当前租户已同步的元数据，先筛选后分页。选表和定位字段均不得自动预览，切表需隔离晚返回的字段与预览。

## JDBC 会话与目录策略

修改 JDBC 连接、会话或目录策略时，按协议在 `JdbcAdapter` 中选择实现，同步和实时键校验须共用目录策略。回归 `JdbcAdapterTest`、`JdbcUrlsTest`、`ConnectionTesterTest` 及下述直连场景。

## 连接池、预览脱敏与时间规则

修改数据源连接、连接池或预览脱敏时，回归 `DataSourceServiceTest`、`ConnectionPoolsTest`、`PreviewMasksTest`、`DataSourceApiTest` 和 E2E 的数据源场景。已保存的密码只能发往原主机、端口和用户名。取连接池必须经 `DataSourceService.pool`，替换下来的连接池交给 `PoolRetirer` 关闭，不得直接 `close`。修改时间字段的编译规则时回归 `TimestampFieldTest` 和 `CompilerSnapshotTest`。修改对比方式时另跑 `TimeResolverTest`、`FollowUpTest`、`DashboardRulesTest` 和 `AnalysisServiceTest`；`dod`、`wow`、`mom`、`yoy` 的含义不得改变，滚动周期的默认环比为 `pop`（上一个等长周期）。修改节假日或工作日时回归 HolidayCalendarTest、HolidayQuestionTest、HolidayApiTest、holidays.test.ts 和 `@holidays`；节假日安排按租户导入，缺少年份时必须先澄清，不得推测日期。

## 直连、方言与网关

修改 SQL Server、ClickHouse 或 Oracle 直连、SQL 方言或网关写法时，另查 `ClickHouseDriverTest`、`VendorDriversTest`、`SystemCatalogTest`、`DialectTest`、`SqlGatewayTest`、`SqlDatasetInspectorTest`、`CalcSqlTest` 和 `DirectSourcesTest`（需要 Docker，由 CI 运行）。另跑 `DialectContractTest`、`GatewayDialectsTest`、`CompilerSnapshotTest` 和 `RealDatabaseTest`（需要 Docker）。方言名和别名统一经 `DialectId` 解析，未知名称不得默认使用 H2。原有方言的快照不得随之改变。网关写出的文本常量必须按目标库转义反斜杠。Oracle 驱动只能由部署方安装，不得加入仓库或依赖；真实 Oracle 用 `OracleLiveTest` 手动验证。限制和原因见[直连说明](../design/direct-sources.md)。

## 文件源、周报与语义发布

涉及文件源、周报或语义发布时，回归 `DatasetApiTest`、`OperationsTest` 和 E2E 的 `@operations` 场景。测试使用隔离元数据库和本地 SMTP 替身，避免连接真实收件人。

## 外部快照

修改外部快照的分页或增量合并时回归 SnapshotPagesTest、SnapshotMergeTest、MergedSnapshotApiTest、SnapshotRefreshApiTest 和 @snapshot-refresh：不得保存部分数据，不得访问响应中给出的地址，主键为空或重复时必须失败。

## 元数据同步与文件版本

修改元数据同步、连接检查或文件导入与版本恢复时，回归 SyncServiceTest、SourceUpkeepApiTest、DataSourceServiceTest、DataSourceApiTest、FileParserTest、DatasetApiTest、SnapshotRefreshApiTest 和 @datasource-upkeep。手动与定时同步共用 `SyncService`，不得绕过影响检查；通知按连续失败去重，不转述数据库原始报错。

## 更新时效与就绪判断

修改更新时效或就绪判断时回归 FreshnessRuleTest、FreshnessProbeTest、FreshnessServiceTest、MonitorReadinessTest、ModelingServiceTest、DelayImpactApiTest、freshness.test.ts 和 @freshness。`T+N HH:MM` 的含义不得改变，缺少信息时视为就绪。修改数据质量检查时另跑 QualityServiceTest、QualityApiTest 和 quality.test.ts：只在库内计数，不得取出字段值，通知按连续未通过去重。

## 质量检查与业务对象目录

修改质量检查版本与覆盖时回归 QualityAssessmentTest、QualityApiTest、QualityServiceTest 和 SharedResultsApiTest。缓存命中也要重新核对覆盖，未完成检查不能沿用上次失败状态作为本次结论。业务对象目录改动回归 OntologyValidatorTest、OntologySnapshotTest、OntologyApiTest、ApiContractTest、ontology.test.ts 和 @business-object。新类型按租户归属，已发布的引用固定版本，审批与提交分离。目录校验不得扫描业务行。
