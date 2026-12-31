# 租户、权限、账号与运行诊断

租户归属、行列权限、结果共享、登录、问数诊断、模型估价和预算调度。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 租户归属与指标试算

修改语义模型读取、数据集或指标发布、口径评审、可见性判断时，回归 TenantIsolationTest、TenantViewTest、TenantOwnershipTest、ArchitectureTest、ModelingServiceTest、MetricServiceTest、SharedResultsApiTest 和 @metric-access。为用户执行的代码须经 `SemanticRepository.current(scope)` 或 `forTenant` 读取语义模型，不得用无参 `current()`；管理员角色不得跨租户。标识冲突、引用检查和错误提示不得带出其他租户的名称。新增语义对象时同时确定归属。修改指标试算（`Replayer`）时另跑 MetricApiTest、ReplayTable.test.tsx 和 metrics.test.ts：按维度拆分须在一条 `QueryService.allRows` 查询里算出新旧口径，由数据库按原值配对，不得用预览行，也不得按显示名称配对或合并（脱敏后不同取值可能同名），省略或截断时必须注明，升级前保存的试算仍须能读取。见[租户归属](../design/tenant-ownership.md)。

## 行列权限与指标可见性

调整行列权限、指标可见性和文件建模时，核查 `DatasetPolicyTest`、`RowRuleComparisonTest`、`ExportAccessApiTest`、`AgentServiceTest`、`DatasetApiTest`、`MetricApiTest` 及浏览器场景 `@metric-access`。

## 结果缓存与导出

修改结果缓存、暂存结果或 CSV 导出时，回归 `SharedResultsTest` 和 `SharedResultsApiTest`。缓存命中后用 `ResultStore.share` 为当前用户登记结果，不得放宽 `ResultStore.get` 的所有者校验。

## 账号与登录

账号、登录或单点登录相关改动回归 AuthLoginApiTest、AccountApiTest、LoginGuardTest、LoginAddressTest、SsoApiTest、StaffosAuthenticationFilterTest、accounts.test.ts、sso.test.ts、api.test.ts 与 @accounts。登录失败提示不得透露账号是否存在。停用账号、重置密码须立即使已有会话失效。临时密码只返回一次，不得写入审计或日志（首次启动自动生成的 admin 密码除外）。身份系统只用回环地址上的替身。详见[账号与登录](../design/accounts-and-sign-in.md)。

## 问数运行诊断

修改[问数运行诊断](../design/observability-p0.md)时联跑 OperationContextTest、OperationTest、DiagnosticApiTest、MonitoringSecurityTest、TenantIsolationTest、OperationStagesTest、QueryMeasurementsTest、ModelUsageFailureTest、diagnostics.test.ts、DeliveryMarker.test.tsx 与 @diagnostics。保留原会话权限和事件序号，回执不得覆盖终态或挤占提问配额。指标只允许固定维度，禁用业务身份直接抓取。修改告警时在 deploy/observability 运行 promtool check rules alerts.yml 和 promtool test rules alerts.test.yml。

## 运行总览与交付诊断

修改[运行总览、模型估价、数据健康与交付诊断](../design/observability-p1.md)时回归 OperationDeskTest、OperationAnalyticsTest、ModelOperationsApiTest、DataHealthApiTest、ReconciliationApiTest、TaskDeliveryTest、ReportPushApiTest、ApiContractTest 和 @operation-desk。保留 @diagnostics 查号和回执回归。估价按调用时点关联历史单价，缺证据留未知；复核不能推断原始问句或写准入。观察调度与重试不得重发，使用回环模型和本地收件替身。

## 持续运营

修改[持续运营](../design/observability-p2.md)时回归 QuestionTraceTest、OperationContextTest、ModelUsageFailureTest、BudgetApiTest、FairQueriesTest、ResourceApiTest、OperationDeskTest、ApiContractTest、@observability-p2 与 P0/P1 诊断场景。断开追踪接收器时仍应完成问数并显示观测损失。预算按每次真实尝试独立预留，未经授权不得自动回退。按元库共享调度上限，不能在仓库查询返回前提前归还名额。发布配对运行 python -B -m unittest discover -s scripts/observability，材料、实测结果和密钥放在仓库外，不得把演练登记为正式准入。
