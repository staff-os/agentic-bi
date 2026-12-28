# 问数运行诊断与指标采集（P0）

[总体设计](observability.md) · [采集器接入与网络隔离](../../deploy/observability/README.md) · [接口契约](../api/openapi.json)

## 如何处理一次故障

用户在问数的「查看处理过程」中复制诊断编号。管理员到「企业 → 运行诊断」粘贴编号，点击「查诊断」。编号是随机 UUID，不包含问题或账号，不赋予任何权限。个人只能查自己的提交，管理员只能看本租户的摘要。业务口径和数据核对继续走原回答的「核对依据」。

| 看到的证据 | 先检查什么 | 不要做什么 |
| --- | --- | --- |
| 未接收 | 查看冲突、限流、权限或派发失败原因。若是冲突，等待原操作结束 | 不要当作第二次取数 |
| 处理中或缺少终态 | 刷新查看最后记录的阶段。核对模型调用、连接获取、数据库执行或事件保存的时长，检查采集丢失告警 | 不要直接重发请求或释放会话占位 |
| 已完成，等待澄清或确认 | 用户有下一步选择。确认计划、编辑计划、重新分析使用各自的编号 | 不要把所有完成操作计入成功出数 |
| 已完成，已保存或已推送，尚未确认展示 | 核对是否为同一浏览器发起，检查前台状态、代理缓冲、重连和回执失败。先从会话历史恢复 | 写出成功不能证明浏览器已经显示。未知不能计为显示失败 |
| 已返回数据，出现模型超时或回退 | 检查实际采用的解析方式，核对条件和口径 | 模型一次调用失败不能直接判为整轮失败 |
| 已显示但数字有争议 | 查看质量暂停、审查结果和原有核对依据，按当前权限验证 | 页面回执不能替代业务验收或计费凭据 |

阶段按照第一次开始的顺序列出。同一阶段并行执行只计重叠区间一次，不同阶段可能嵌套。例如数据库执行包含取连接时间，查看总时间使用服务端耗时。过程快照有短暂延迟，卡住时先刷新。终态写入前生成快照，因此服务端总耗时未计入最后一次终态落库及其后的网络传输。页面计时使用浏览器自己的时钟，不与服务端时钟相减。

## 技术边界

- 对问数、计划确认、重新分析和节点编辑，在 MVC 参数校验和业务限流前分配编号。已进入该处理链的响应带 `X-Operation-Id`，成功响应体也有 `operationId`。安全过滤器或网关直接拒绝的请求不经过这里。没有会话的定时任务和 MCP 不在首期范围内。
- 通过 `OperationContext` 显式传递只记录阶段与结果的观察器。问数、计划和并行节点使用独立的业务权限上下文。序号与编号一起落库，历史、推送及跨实例补读保持同一编号。监控失败不重试业务动作。
- `GET /api/v1/diagnostics/operations/{id}` 返回三级状态、原因码、阶段耗时、缓存与回退情况。访问写入操作审计。无权限、已过期、已删除的记录均不可读。响应不返回会话标识、用户、问句、模型内容、SQL、结果和物理名称。
- `POST /api/v1/diagnostics/operations/{id}/receipt` 仅原提问人能提交，必须绑定同一次提交的 `turn_done` 序号。状态只前进，重复或迟到的低级别回执不会覆盖已有展示时间。耗时限 0 至 3,600,000 毫秒。回执有独立限流，和业务 API 使用相同的每分钟配额值。
- 浏览器仅跟踪本页提交。识别出回复后在前台绘制时记录首屏，在终态对应的回复树提交并跨过绘制帧后报告展示。恢复连接和实时接收分开，主动浏览历史不追加页面回执。渲染回执只说明前台界面完成渲染，无法推断用户阅读或理解。
- Flyway V58 在 `session_event` 加入编号、脱敏终态与交付列，原业务载荷不变。查询优先读已提交终态。初始接收或拒绝记录在 HTTP 响应写出前同步写入 `operation_diagnostic`（失败仅计数降级，不改变原响应），后续中间快照由单线程有界队列（1,024 项）异步更新。队列满或写入失败计数告警，可能缺少中间步骤。删除会话时删除关联摘要和事件。未关联会话的拒绝只保留至过期。
- 超时判断使用真实经过时间，独立于演示业务日期。普通问数默认 30 秒，计划分析 300 秒，分别用 `BI_DIAGNOSTICS_ASK_MS`、`BI_DIAGNOSTICS_ANALYSIS_MS` 配置。每 15 秒检查未结束的记录，超时仅影响观测，不取消业务。迟到的终态保留超时标记。默认保留 7 天，`BI_DIAGNOSTICS_RETENTION_DAYS` 支持 1–90 天。读接口即时检查有效期，后台每小时清理过期诊断，保留原会话。
- 构建前端时可独立设置 `VITE_BI_DIAGNOSTICS=false` 隐藏展示入口、`VITE_BI_RECEIPTS=false` 停止回执，重新构建生效。取消专用采集凭据并重启可关闭抓取。回退应用保留 V58 的增量列和现有权限保护，不降级或重建业务库。

## 值班指标

| Prometheus 样本名 | 含义 |
| --- | --- |
| `bi_operation_acceptance_total` | 按入口和接收结果看已接收、冲突、限流、拒绝、无效及服务失败 |
| `bi_operation_completed_total` | 按入口、技术状态、业务结果确认终态 |
| `bi_operation_duration_seconds_bucket`、`bi_operation_stage_seconds_count` | 已结束操作的延迟分布、各阶段的执行次数。阶段按每次调用计时，不能代替整轮时长 |
| `bi_query_request_seconds_count`、`bi_query_seconds_count` | 各查询入口请求数及原缓存流程实际执行段次数。缓存命中不增加后者 |
| `bi_query_cache_seconds_count`、`bi_query_stage_seconds_count` | 缓存决策、编译和各取数阶段。常规命中率只纳入可用命中、未命中和共享失败，不纳入绕过与仅缓存未命中 |
| `bi_delivery_connection_total`、`bi_delivery_disconnect_total`、`bi_delivery_gap_total` | SSE 新建或带游标恢复、连接关闭、服务端待补事件超过缓冲上限。正常关闭也计入关闭数 |
| `bi_delivery_receipt_total`、`bi_delivery_first_seconds_count`、`bi_delivery_render_seconds_bucket` | 实时或恢复模式的有效状态推进、首个内容与最终展示时间。仅已报回的样本，不代表全部用户 |
| `bi_operation_overdue_total`、`bi_operation_duplicate_total`、`bi_telemetry_dropped_total`、`bi_model_usage_dropped_total` | 到期未结束、重复终态或投影冲突、观测丢弃、非计费用量登记失败 |

[告警规则](../../deploy/observability/alerts.yml)覆盖抓取失联、到期未结束、观测缺失、页面交付失败、已结束操作超时或失败比例升高。最后一项使用 1 小时和 5 分钟双窗口，近 5 分钟至少 20 个样本。它用于试运行，不是按接收批次结算的正式 SLO。未接入外部通知时，在 Prometheus 的 Alerts 查看。告警回落后，核对新探针和新的成功操作再判断业务是否恢复。

## 复验

1. 后端运行 `OperationContextTest`、`OperationTest`、`DiagnosticApiTest`、`MonitoringSecurityTest`、`TenantIsolationTest`、`OperationStagesTest`、`ModelUsageFailureTest`、`QueryMeasurementsTest` 及仓库问数与会话回归。
2. 在 `e2e/` 运行 `npm run e2e -- --tags "@diagnostics or @question-conflict or @models or @dialogue"`。恢复场景先截断第一条连接，只返回真实历史的首条消息，再由真实后端续传。核对两种主题、单次展示和管理员脱敏查号。
3. 在 `deploy/observability/` 运行 `promtool check rules alerts.yml` 及 `promtool test rules alerts.test.yml`。临时断开采集并恢复，检查业务连续性、抓取状态、告警触发与恢复。
4. 使用独立 PostgreSQL 元数据库启动两个实例。在 B 订阅，在 A 提问，核对 B 收到的连续序号和同一编号。B 提交页面模拟回执，在 A 用同租户管理员查摘要，再验证删除后两端均不可查。真实浏览器展示验证单独进行。

后续已增加[本租户趋势、模型估价、数据质量关联和任务运行分析](observability-p1.md)。上文五条告警为 P0 范围，P1 另增两条。后续的[跨系统追踪与运行控制](observability-p2.md)另增两条，追踪默认关闭。
