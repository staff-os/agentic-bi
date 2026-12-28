# 问数操作追踪

默认关闭。采集器只接收应用显式构造的白名单数据，不抓取容器日志、原始异常、环境变量或 JDBC 自动埋点。生产部署应把调试出口换成内部受控存储，限定访问并配置保留周期。跨主机部署请使用 HTTPS 和受保护的采集网络。

## 回环验收

用官方 OpenTelemetry Collector 核心版执行 `otelcol validate --config=collector.yml`，再执行 `otelcol --config=collector.yml`。示例仅监听本机 IPv4 回环，应用和采集器需在同一网络命名空间。仅在隔离测试进程配置以下变量，使用合成数据和回环模型。

```text
BI_TRACE_ENDPOINT=http://127.0.0.1:4318/v1/traces
BI_TRACE_SAMPLE_PERCENT=100
BI_TRACE_LOGS=true
BI_TRACE_PROPAGATE=true
BI_TRACE_ENVIRONMENT=lab
BI_RELEASE_ID=test-01
```

1. 提问后从授权的诊断摘要取 `traceId`。在采集器检查 `bi.ASK`、路由、编译、取数、审查和事件保存等实际执行过的阶段，确认日志和追踪使用相同的 span ID。并行节点各有独立编号，阶段可重叠。
2. 模型侧检查 W3C `traceparent`。在另一实例续连同一会话，检查 `bi.SSE_RESUME` 和 `bi.RENDERED` 按已提交终态中的编号关联。两个实例须都启用。后续交付记录是服务端观察到的时间点，不把客户端时钟当作服务端耗时。
3. 停止采集器再提问，检查诊断摘要仍可读，`bi_trace_dropped_total{reason="transport"}` 与 `bi_telemetry_dropped_total` 增长。恢复后发起新操作，检查 `bi_trace_exported_total` 增长。丢弃的数据不重传，不因追踪中断重跑业务请求。

## 参数与边界

- `BI_TRACE_ENDPOINT` 只接受以 `/v1/traces` 结尾、没有用户信息、查询参数或片段的 HTTP(S) 端点。不跟随重定向。留空或无效时关闭。使用 [OTLP/HTTP JSON](https://opentelemetry.io/docs/specs/otlp/)，`BI_TRACE_LOGS=true` 时向同一地址下的 `/v1/logs` 发送有限结构化日志。采集器自身的标准输出不得未经审核进入公共日志系统。
- `BI_TRACE_SAMPLE_PERCENT` 为成功操作采样百分比（默认 10，取 0 至 100）。失败、慢于操作时限、回退与被拒绝的操作优先保留。按操作结束时的结果决定是否导出。每轮最多 192 个子阶段，超量计损。请求未产生终态时可用本地超时记录排查，不伪造结束 span。诊断中的 `sampled` 表示本机采样决定，不代表采集器已持久化。
- `BI_TRACE_GATEWAY` 默认留空，忽略所有入站追踪头，生成独立随机编号。只有配置的直连地址可信任单个合法 v00 追踪头。启用前必须由网关剥离外部传入的追踪头并自行生成。不得信任转发头中的客户端地址，禁用伪造源地址的代理重写。不会转发 tracestate 和 baggage。
- `BI_TRACE_PROPAGATE=true` 才在应用自带的兼容模型和向量等 JSON HTTP 请求上发送 [W3C traceparent](https://www.w3.org/TR/trace-context/)，应先确认所有目标均可信。下游自行采样，不保证事后优先保留的操作能还原下游内部步骤。外部注入的 Spring AI ChatClient 由调用方配置追踪头。不会把追踪标识写入生成的 SQL 或发送给通知收件方。
- `BI_TRACE_ENVIRONMENT` 和 `BI_RELEASE_ID` 仅接受以字母或数字开头的字母数字、点、短横线和下划线，分别至多 32 和 63 字符。只用公开环境类型和版本标识，不要包含客户或主机信息。仅输出服务名、随机实例编号、上述安全标识、随机链路编号、固定的阶段和结果、时间与耗时。
- 追踪与日志使用独立单线程和 256 项队列，连接超时 1 秒，请求超时 2 秒。积压见 `bi_trace_queue`，主动采样舍弃见 `bi_trace_excluded_total`，采集失败和截断见 `bi_trace_dropped_total` 的固定原因码。采样数据不可用于计费、审批或以全量为分母的可靠性计算。
