# 可观测性设计（P0：日志关联、核心指标与管理端口隔离）

> **状态**：待评审（P0 技术设计）
> **适用范围**：`bi-engine`、`bi-agent`、`bi-app`、`frontend`、`deploy/`
> **演进定位**：本文聚焦 **P0 阶段（排障止血与基础可观测补齐）**，同时为 P1（OpenTelemetry 分布式追踪）、P2（前端 RUM 与运维套件）、P3（产品内可观测驾驶舱）预留统一接口。

---

## 1. 背景与现状盘点

智析 BI 是集 **SemQ 语义查询引擎（Calcite + 多方言 JDBC）**、**快慢双路径 Agent（规则 + LLM + 向量/图谱）**、**独立隔离审查（`bi-review`）** 与 **多租户 SSE 流式交互** 于一体的复合系统。目前代码库已有部分可观测骨架，但在生产排障与运行态监控上存在明显盲区：

| 维度 | 现状（已实现） | 关键缺口（P0 优先解决） |
| --- | --- | --- |
| **指标与端点** | 引入 `spring-boot-starter-actuator` 与 `micrometer-registry-prometheus`；暴露 `health,info,prometheus`；已有 `bi.query`（Observation）及 8 个 AI/影子模式 Counter（`bi.question.unclear`、`bi.hints.*`、`bi.graph.*`、`bi.review.structure*`） | 缺少缓存命中率、编译/JDBC 分段耗时、返回行数、动态连接池/退场队列水位、LLM 实时延迟与错误分类、SSE 活跃连接、ShedLock 定时任务执行状态 |
| **日志与关联** | 约 18 个类零散使用 SLF4J；`ApiExceptionHandler` 仅对 `INTERNAL` 打错误日志 | 无 `logback-spring.xml`、无结构化 JSON 输出、无 `MDC`（`traceId`/`tenant`/`sessionId`）、异步虚拟线程上下文断链、错误响应不返回 `traceId` |
| **LLM 观测** | `ModelCatalog` 在 `llm_usage` 表累计 `calls/failures/elapsed_ms/tokens` | 仅存全量累加值，无实时 P95/P99 延迟、未拆分 `prompt_tokens`/`completion_tokens`、未区分超时/限流/解析错误 |
| **端点隔离** | `SecurityConfig` 放行 `/actuator/health/**`，拦截 `/actuator/prometheus` | `/actuator/prometheus` 被业务 JWT 拦截导致 Prometheus 采集受阻；`nginx.quickstart.conf` 整段反代 `/actuator/` 存在暴露面风险 |
| **前端诊断** | `ErrorBoundary` 做界面降级；`ApiError` 解析稳定错误码 | 报错界面无诊断码（`traceId`），用户反馈问题无法秒级反查后端日志 |

### 1.1 P0 目标与非目标

**P0 目标**：
1. **日志可检索、链路可串联**：生产环境默认输出单行 JSON 结构化日志；每个 HTTP 请求、异步问数虚拟线程与定时任务均具备唯一 `traceId` 及 `tenant` 上下文，异常响应向前端回传 `traceId`。
2. **核心链路指标全覆盖**：覆盖「语义查询引擎 → 动态连接池 → LLM 调用 → SSE 会话流 → ShedLock 定时任务」五大盲区，全部通过标准 Prometheus 格式暴露。
3. **管理端口与业务端口安全隔离**：支持独立管理端口（生产默认 `8081`）无业务 JWT 采集 `/actuator/prometheus`，同时保证本地开发、`quickstart` 及 StaffOS 平台探针平滑兼容。

**P0 非目标（留待 P1–P3）**：
* 不在 P0 引入外部 OTel Collector / Tempo / Loki 强依赖（P1 接入 `micrometer-tracing-bridge-otel`）。
* 不在 P0 改造前端完整 RUM / Web Vitals 上报管道（P0 仅在错误提示与 `ErrorBoundary` 透出 `traceId` 诊断码，完整上报在 P2）。
* 不在 P0 新增产品内可观测驾驶舱 UI（P3 推进）。

### 1.2 核心设计原则

1. **严格守住隐私与低基数红线**（延续 `UnclearQuestions` 与 `Reviews.Observer` 的既有约束）：
   * Prometheus Metric Tag **严禁**包含问句原文、SQL 明文、过滤条件值、业务字段值、`userId`、`sessionId`、`fingerprint` 等敏感或高基数维度。
   * 高基数排障信息（如 `traceId`、`sessionId`、`fingerprint`）只进入结构化日志（MDC/慢查询日志），且日志严禁打印密钥、Token、原始业务行数据。
2. **保持模块边界与零冗余依赖**：
   * `bi-engine` 当前仅依赖 `micrometer-observation`（不依赖 `micrometer-core`）。P0 保持该轻量边界：连接池与退场队列在 `bi-engine` 暴露只读统计快照，由 `bi-app` 统一注册 Micrometer `Gauge`；查询分段耗时通过 `ObservationRegistry` 记录。
   * 结构化 JSON 日志直接使用 Spring Boot 4 内置 `StructuredLogging`（`ecs` / `logstash`），**不引入额外第三方 Logback Encoder 依赖**。
3. **适配 Java 21 虚拟线程**：项目已开启 `spring.threads.virtual.enabled: true`，所有跨线程异步派发（`SessionController`、`PlanExecutor`）必须显式捕获并恢复 MDC 上下文，且在任务结束时严格 `clear()`，防止上下文污染。

---

## 2. 模块一：结构化日志与 MDC / TraceId 全链路透传

### 2.1 TraceId 协议与生成规则

统一兼容 W3C Trace Context 与传统网关头，便于 P1 无缝升级为 OpenTelemetry：

1. **入站提取优先级**：
   1. `traceparent`（符合 `00-<32位hex traceId>-<16位hex spanId>-<2位flags>`）：提取其中的 32 位小写 hex `traceId`；
   2. `X-Trace-Id` 或 `X-Request-Id`（仅接受 `^[a-zA-Z0-9_-]{8,64}$`，防止日志注入攻击）；
   3. 以上均缺失或非法时，使用 `SecureRandom` / `UUID` 生成 32 位小写 hex（128-bit，与 OTel TraceId 格式完全一致）。
2. **出站回写**：所有 HTTP 响应（含正常响应、SSE 建连响应、`ApiExceptionHandler` 错误响应）统一写入响应头 `X-Trace-Id`。

### 2.2 MDC 字段规范

| MDC Key | 含义 | 填充时机 | 脱敏与约束 |
| --- | --- | --- | --- |
| `traceId` | 请求或后台任务的唯一追踪标识 | HTTP Filter 入口 / 定时任务切面入口 | 32 位 hex 或合法外部 ID |
| `tenant` | 当前租户标识 | 鉴权完成后从 `CurrentScope.get().tenant()` 写入 | 匿名请求为 `-` |
| `sessionId` | 对话会话 ID（可选） | `SessionController` 路径变量 `{id}` 与异步问数任务 | 非会话请求省略 |
| `job` | 定时任务名称（可选） | `@Scheduled` / `@SchedulerLock` 切面 | 仅后台任务填充 |

> **注意**：MDC 不存放 `userId` 之外的个人隐私字段，也不存放用户提问文本或 SQL 文本。

### 2.3 同步与异步上下文传播

```mermaid
flowchart LR
    Client["前端 / 网关"] -->|"traceparent / X-Request-Id"| F1["TraceIdFilter (HIGHEST_PRECEDENCE)"]
    F1 -->|"MDC: traceId"| Sec["Spring Security 鉴权链"]
    Sec --> F2["ScopeMdcFilter (鉴权后)"]
    F2 -->|"MDC: tenant"| Ctrl["Controller / SessionController"]
    Ctrl -->|"MdcContextExecutor.wrap"| VT["Virtual Thread (异步问数 / PlanExecutor)"]
    VT -->|"恢复 traceId/tenant/sessionId"| Engine["QueryService / LLM / Review"]
    Ctrl -->|"响应头 X-Trace-Id + ApiError.traceId"| Client
```

1. **两段式 Servlet Filter**（位于 `bi-app` `io.staffos.governance.observability`）：
   * `TraceIdFilter`（`Ordered.HIGHEST_PRECEDENCE`）：解析/生成 `traceId`，写入 `MDC` 与 `HttpServletResponse` 的 `X-Trace-Id`，在 `finally` 中 `MDC.clear()`。确保鉴权失败（401/403）与参数校验失败（400）的日志和响应也带有 `traceId`。
   * `ScopeMdcFilter`（挂载在 `SecurityConfig` 鉴权过滤器之后）：若存在已认证 `Scope`，将 `tenant` 写入 `MDC`；若请求路径匹配 `/api/v1/sessions/{id}/...`，同步写入 `sessionId`。
2. **异步虚拟线程上下文传播**：
   * 在 `AgentConfig` 中为 `agentExecutor` 包装 `MdcContextExecutor`（装饰 `ExecutorService`，提交任务时捕获 `MDC.getCopyOfContextMap()`，执行前恢复、执行后还原/清理）。
   * `SessionController.message(...)`（[SessionController.java](../../backend/bi-app/src/main/java/io/staffos/app/web/SessionController.java)）提交的异步问数任务、以及 `PlanExecutor` 的并行归因步骤均自动继承父请求的 `traceId`、`tenant` 与 `sessionId`。
3. **定时任务上下文**：
   * 新增 `ScheduledJobAspect`（拦截 `@Scheduled`），每次触发生成新的 `traceId` 并设置 `MDC.put("job", jobName)`，任务结束后清理 `MDC`。

### 2.4 结构化日志配置（Spring Boot 4 原生）

利用 Spring Boot 4 内置结构化日志能力，通过环境变量 `BI_LOG_FORMAT` 控制输出形态，无需新增 Logstash/Jackson Logback 依赖：

```yaml
logging:
  structured:
    format:
      console: ${BI_LOG_FORMAT:} # 本地默认空（人类可读文本）；生产设为 ecs 或 logstash
  pattern:
    # 文本模式下统一附带 traceId 与 tenant，便于本地联调与单测排查
    console: "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] [%X{traceId:-}/%X{tenant:-}] %logger{36} - %msg%n"
```

* **生产/容器环境**（`deploy/docker-compose.yml`）：默认设置 `BI_LOG_FORMAT=logstash`（单行 JSON，自动平铺 `MDC` 中的 `traceId`、`tenant`、`sessionId`、`job` 及堆栈信息），可直接被 Fluent Bit / Promtail / Filebeat 采集。
* **本地开发与测试**：默认不设置 `BI_LOG_FORMAT`，保持带 `[traceId/tenant]` 的简洁文本输出。

### 2.5 错误响应与前端诊断码闭环

1. **后端 `ApiError` 扩展**（[ApiError.java](../../backend/bi-app/src/main/java/io/staffos/governance/web/ApiError.java)）：
   * 扩展为 `public record ApiError(String code, String message, Map<String, Object> details, @Nullable String traceId)`，并保留三参数兼容构造函数 `ApiError(code, message, details)`（委托 `traceId = MDC.get("traceId")`），避免破坏现有测试调用。
   * [ApiExceptionHandler.java](../../backend/bi-app/src/main/java/io/staffos/governance/web/ApiExceptionHandler.java) 补充兜底 `@ExceptionHandler(Exception.class)` 记录 `LOG.error("Unhandled error", e)` 并返回 `ErrorCode.INTERNAL` + `traceId`；4xx 业务异常记录 `LOG.warn("API error code={} status={}", e.code(), status)`（不含敏感请求体）。
2. **前端 `ApiError` 与诊断码透出**：
   * [frontend/src/lib/api.ts](../../frontend/src/lib/api.ts) 的 `ApiError` 增加可选只读属性 `traceId?: string`（优先读响应 JSON 的 `traceId`，回退读 `response.headers.get('X-Trace-Id')`）。
   * 5xx 或未预期错误提示（及 [ErrorBoundary.tsx](../../frontend/src/components/ErrorBoundary.tsx)）在次要位置以 `text-xs text-muted bi-num` 展示「诊断码：`traceId`」并支持复制，遵循石墨极简规范且不破坏既有 E2E 语义钩子。

---

## 3. 模块二：核心引擎、连接池、LLM 与定时任务指标体系

### 3.1 指标命名与基数守则

* 业务与平台指标统一前缀 `bi.*`；LLM 指标遵循 OpenTelemetry GenAI 语义规范前缀 `gen_ai.*`。
* 所有 Prometheus 指标在导出时自动附带全局标签 `application=bi-platform`（已在 `application.yml` 配置）。
* **基数上限约束**：单个 Metric 的时间序列笛卡尔积控制在 `< 200`；禁止以 `tenant`、`userId`、`sessionId`、`ds_key`（动态数据源键）、`sql`、`fingerprint` 作为高基数 Prometheus Tag。

### 3.2 语义查询引擎指标（`QueryService`）

当前 [QueryService.java](../../backend/bi-engine/src/main/java/io/staffos/query/QueryService.java) 仅在缓存未命中后的 `run(...)` 包裹了单一 `bi.query` Observation。P0 进行以下细化（保持 `bi-engine` 仅依赖 `micrometer-observation`）：

| 指标 / Observation 名称 | 类型 | 低基数 Tag | 说明 |
| --- | --- | --- | --- |
| `bi.query.cache` | Counter（通过 Observation Event 或轻量 `QueryMetrics` 回调） | `result=hit\|miss\|bypass` | 覆盖缓存命中、未命中、显式绕过与 `only` 失败 |
| `bi.query.compile` | Observation (Timer) | `dialect`、`outcome=ok\|error` | SemQ 校验 + 行列权限裁剪 + Calcite SQL 编译耗时 |
| `bi.query`（既有，升级） | Observation (Timer) | `dialect`、`outcome=ok\|timeout\|error` | 外部库 JDBC 执行耗时（**移除 `datasets` 拼接串作为低基数 Tag**，防止多表组合导致基数爆炸；`dataSource` 改按 `dialect` 聚合，`dataSource`/`datasets`/`fingerprint` 下沉为高基数 KeyValue 供 Trace 与慢查询日志使用） |
| `bi.query.rows` | DistributionSummary | `truncated=true\|false` | 实际返回行数分布与触发行数上限截断的频次 |

**慢查询结构化日志**：在 `QueryService.run(...)` 结束时，若执行耗时 ≥ `BI_SLOW_QUERY_MS`（默认 `3000ms`），输出一条 `WARN` 日志：
```text
Slow query detected: dialect=postgresql, dataSource=dw_main, datasets=[orders], fingerprint=a1b2c3, durationMs=4210, rows=1000, truncated=true
```
（严禁打印 `compiled.sql()` 与 `compiled.params()`，避免泄露业务数据值与行权限过滤条件。）

### 3.3 动态连接池与退场队列指标

当前存在两类动态 HikariCP 连接池：[ConnectionPools.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/ConnectionPools.java)（直连业务库）与 [FilePoolCache.java](../../backend/bi-app/src/main/java/io/staffos/app/store/FilePoolCache.java)（文件源内存 H2 池），均通过 [PoolRetirer.java](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/PoolRetirer.java) 优雅退场。

**设计方式**：为防止按每个租户数据源注册独立 Hikari Meter 导致 Prometheus 基数失控及池销毁后 Meter 泄漏，在 `ConnectionPools`、`FilePoolCache` 和 `PoolRetirer` 暴露轻量只读聚合方法（例如 `PoolStats snapshot()`），由 `bi-app` 的 `PoolMetricsBinder` 注册固定数量的聚合 `Gauge`：

| 指标名称 | 类型 | Tag | 含义与告警价值 |
| --- | --- | --- | --- |
| `bi.pool.count` | Gauge | `kind=datasource\|file` | 当前活跃动态连接池总数 |
| `bi.pool.connections` | Gauge | `kind=datasource\|file`, `state=active\|idle\|awaiting` | 所有动态池的聚合活跃/空闲/等待连接数（`awaiting > 0` 立即预警连接耗尽） |
| `bi.pool.retiring` | Gauge | `kind=datasource\|file` | `PoolRetirer` 中等待关闭的旧池数量（持续 > 0 说明存在长事务/泄漏连接阻塞退场） |
| `bi.pool.file_cache.cells` | Gauge | 无 | `FilePoolCache` 当前加载的总单元格数（反映文件源内存水位） |

### 3.4 LLM 运行时指标（对齐 OTel GenAI 规范）

在 [CompatibleLlmClient.java](../../backend/bi-app/src/main/java/io/staffos/app/config/CompatibleLlmClient.java) 中，将 `Reply` 扩展为同时解析 `prompt_tokens`、`completion_tokens` 与 `total_tokens`（兼容仅返回 `total_tokens` 的服务商，缺省记 `-1`）。

在 [ModelCatalog.java](../../backend/bi-app/src/main/java/io/staffos/app/config/ModelCatalog.java) 与默认 `LlmClient` 装配处统一接入 `LlmMetrics`（与既有 `llm_usage` 数据库计数并行，互不影响）：

| 指标名称 | 类型 | Tag | 说明 |
| --- | --- | --- | --- |
| `gen_ai.client.operation.duration` | Timer（开启直方图 SLO 桶：`0.5s, 1s, 2s, 5s, 10s, 25s`） | `model`（标准化模型名）、`outcome=ok\|timeout\|http_4xx\|http_5xx\|connect_error\|empty\|aborted` | 实时监控 LLM P50/P95/P99 延迟与失败原因分布 |
| `gen_ai.client.token.usage` | Counter | `model`、`token_type=input\|output\|total` | 实时监控 Token 消耗速率与成本异常突增 |
| `bi.llm.fallbacks` | Counter | `reason=timeout\|error\|invalid_json` | 统计模型解析失败并自动降级为本地规则引擎的频次 |

### 3.5 SSE 会话流与 ShedLock 定时任务指标

1. **SSE 会话流**（[SessionController.java](../../backend/bi-app/src/main/java/io/staffos/app/web/SessionController.java)）：
   * `bi.sse.active`（Gauge）：当前打开的 `SseEmitter` 数量（`AtomicInteger` 维护，建连 `+1`，`onCompletion`/`onTimeout`/`onError` 幂等 `-1`）。
   * `bi.sse.closed`（Counter，`reason=complete|timeout|error`）：观测流式连接异常断流比例。
2. **后台定时任务**（覆盖 `bi-app` 全部 14 个 `@Scheduled` 任务，包括 `datasource-check`、`datasource-sync`、`freshness-probe`、`quality-check`、`file-refresh`、`snapshot-refresh`、`monitor-scheduler`、`report-scheduler`、`metric-release`、`smtp-outbox` 等）：
   * 通过 `ScheduledJobAspect` 统一计时与计数，无需逐个任务手写埋点：
   * `bi.job.duration`（Timer，`job=<任务名>`，`outcome=ok|error`）
   * `bi.job.executions`（Counter，`job=<任务名>`，`outcome=ok|error`）

---

## 4. 模块三：管理端口隔离与探针/代理兼容性设计

### 4.1 现状耦合点核查

直接将 `management.server.port` 硬编码为 `8081` 会引发以下 3 处兼容性问题，必须在设计中一次性闭环：

1. **平台部署探针**：[deploy/staffos/product-manifest.yaml](../../deploy/staffos/product-manifest.yaml) 与 `backend/bi-app/src/main/resources/staffos/product-manifest.yaml` 声明后端 `healthCheck: /actuator/health`（平台网关默认探测业务端口 `8080`）。
2. **容器健康检查**：[deploy/docker-compose.yml](../../deploy/docker-compose.yml) 健康检查请求 `http://127.0.0.1:8080/actuator/health/readiness`。
3. **独立体验 Nginx 代理**：[deploy/nginx.quickstart.conf](../../deploy/nginx.quickstart.conf) 当前将整个 `/actuator/` 前缀反代至 `bi-api:8080/actuator/`。

### 4.2 隔离方案（向后兼容 + 生产默认隔离）

1. **可配置管理端口**（[application.yml](../../backend/bi-app/src/main/resources/application.yml)）：
   ```yaml
   management:
     server:
       port: ${BI_MANAGEMENT_PORT:${server.port:8080}}
     endpoints:
       web:
         exposure:
           include: health,info,prometheus
     endpoint:
       health:
         probes:
           enabled: true
         show-details: when-authorized
   ```
   * **本地开发与自动化测试**：不设置 `BI_MANAGEMENT_PORT`，与业务端口一致（或随机端口），`MockMvc` 与现有测试零修改通过。
   * **生产/平台部署**（`deploy/docker-compose.yml`）：显式设置 `BI_MANAGEMENT_PORT=8081`，**不向宿主机或公网映射 `8081`**，仅在容器内网（`bi_internal` / 监控网络）供 Prometheus 抓取 `http://bi-api:8081/actuator/prometheus`。
2. **端口感知的安全策略**（[SecurityConfig.java](../../backend/bi-app/src/main/java/io/staffos/governance/security/SecurityConfig.java)）：
   * 当 `managementPort != serverPort`（独立管理端口启用）时：
     * 通过独立 `SecurityFilterChain`（`@Order(1)`，仅匹配 `request.getLocalPort() == managementPort`）放行管理端口上的 `/actuator/health/**`、`/actuator/info`、`/actuator/prometheus`，实现内网免业务 JWT 采集。
     * 业务端口 `8080` 上不再暴露 `/actuator/prometheus`。
   * 当 `managementPort == serverPort`（同端口模式）时：保持现有行为，`/actuator/health/**` 放行，`/actuator/prometheus` 需认证，防止公网或未认证流量泄露运行指标。
3. **业务端口轻量存活端点（兼容 StaffOS 平台网关）**：
   * 当 `BI_MANAGEMENT_PORT=8081` 时，Spring Boot 会将 `/actuator/**` 全部迁移至 `8081`。为避免 StaffOS 网关探测 `bi-api:8080` 失败：
     * 在 `deploy/docker-compose.yml` 中，容器 `healthcheck` 同步更新为探测 `http://127.0.0.1:${BI_MANAGEMENT_PORT:-8081}/actuator/health/readiness`。
     * 在业务端口保留轻量只读 `GET /healthz`（返回 `200 ok`，放行认证，不暴露任何内部细节），并将 `product-manifest.yaml` 中的健康检查对齐为 `/healthz`（或由部署方选择保留 `BI_MANAGEMENT_PORT=8080`）。
4. **收口 `nginx.quickstart.conf`**：
   * 保留独立体验 `web` 与平台部署 `web-platform` 的配置差异；将 [deploy/nginx.quickstart.conf](../../deploy/nginx.quickstart.conf) 中的 `location /actuator/` 收窄为仅代理 `location /actuator/health`（拒绝经公网 Nginx 访问 `/actuator/prometheus` 与 `/actuator/info`）。

---

## 5. 新增配置项与环境变量

实施时需同步更新 [deploy/.env.example](../../deploy/.env.example) 与 [container-publishing.md](container-publishing.md)：

| 环境变量 | 默认值（本地） | 生产推荐值 | 说明 |
| --- | --- | --- | --- |
| `BI_LOG_FORMAT` | 空（可读文本） | `logstash` | 日志输出格式；支持空、`logstash`、`ecs` |
| `BI_MANAGEMENT_PORT` | 与 `server.port` 一致 | `8081` | Actuator 独立管理端口，仅内网开放给 Prometheus |
| `BI_SLOW_QUERY_MS` | `3000` | `3000` | 外部业务库慢查询 WARN 日志阈值（毫秒） |

---

## 6. 实施清单与验证门禁

### 6.1 分模块改动清单

| 模块 | 新增 / 修改文件 | 核心改动 |
| --- | --- | --- |
| `bi-engine` | `QueryService.java`、`ConnectionPools.java`、`PoolRetirer.java` | 拆分 `bi.query.compile` / `bi.query.cache` / `bi.query` / `bi.query.rows`；移除高基数 `datasets` 标签；补充慢查询日志；暴露连接池只读统计快照 |
| `bi-app` | `io.staffos.governance.observability/*`（新增 `TraceIdFilter`、`ScopeMdcFilter`、`MdcContextExecutor`、`PoolMetricsBinder`、`LlmMetrics`、`ScheduledJobAspect`） | 全链路 MDC 透传、异步虚拟线程上下文包装、动态连接池与退场队列 Gauge、LLM 指标、定时任务切面 |
| `bi-app` | `CompatibleLlmClient.java`、`ModelCatalog.java`、`SessionController.java`、`ApiError.java`、`ApiExceptionHandler.java`、`SecurityConfig.java`、`application.yml` | 拆分 prompt/completion tokens；SSE 活跃/关闭指标；`ApiError` 透出 `traceId`；管理端口隔离安全链；结构化日志配置 |
| `frontend` | `src/lib/api.ts`、`src/components/ErrorBoundary.tsx`（及通用错误提示组件） | 解析 `traceId`（Body / `X-Trace-Id`），在错误降级视图展示可复制诊断码 |
| `deploy` | `docker-compose.yml`、`nginx.quickstart.conf`、`.env.example`、`staffos/product-manifest.yaml` | 启用 `BI_LOG_FORMAT=logstash` 与 `BI_MANAGEMENT_PORT=8081`、收窄 Nginx `/actuator/health`、更新容器探针 |
| `docs` | `docs/api/openapi.json`、`docs/design/architecture.md`、`docs/design/container-publishing.md` | 同步 `ApiError.traceId` 契约与部署端口说明 |

### 6.2 自动化测试与验证门禁

1. **后端新增测试**：
   * `ObservabilityFilterTest`：验证 `traceparent` / `X-Request-Id` 提取、非法字符拦截（防日志注入）、响应头 `X-Trace-Id` 回写、异常响应 `ApiError.traceId` 一致性及请求结束后 MDC 清理。
   * `MdcContextExecutorTest`：验证虚拟线程异步执行时 `traceId`/`tenant`/`sessionId` 正确继承与执行后清理。
   * `QueryMetricsTest` & `PoolMetricsTest`：使用 `SimpleMeterRegistry` 验证 `bi.query.cache`（hit/miss/bypass）、`bi.query.rows`、`bi.pool.connections`、`bi.pool.retiring` 准确计数，且不包含高基数 Tag。
   * `LlmMetricsTest` & `ScheduledJobAspectTest`：验证 `gen_ai.client.operation.duration`、`gen_ai.client.token.usage`（input/output）与 `bi.job.executions`。
   * `ManagementPortSecurityTest`：验证独立管理端口放行 `/actuator/prometheus` 且业务端口拦截。
2. **既有回归门禁**：
   * 后端全量门禁：`node backend/verify.mjs`（覆盖 Spotless、Checkstyle、SpotBugs、ArchUnit、JaCoCo ≥ 70%、`ApiContractTest`、`DataSourceServiceTest`、`ModelApiTest`、`SessionStreamTest`）。
   * 前端门禁：`cd frontend && npm run check && npm run build`。
   * 仓库卫生门禁：`node scripts/check-text-hygiene.mjs` 与 `yamllint -c config/lint/.yamllint.yml .`。

### 6.3 验收标准（DoD）

* 发起一次问数请求（含异步 SSE 推送与内部查询），所有相关后端日志均包含同一 `traceId` 与正确的 `tenant`/`sessionId`。
* 触发一次受控错误，前端收到 `X-Trace-Id` 与 `ApiError.traceId`，并在界面展示可复制的诊断码，通过该 ID 可在日志中直接定位完整堆栈。
* 抓取 `http://bi-api:8081/actuator/prometheus` 可稳定获取 `bi_query_*`、`bi_pool_*`、`gen_ai_client_*`、`bi_sse_*`、`bi_job_*` 指标；经业务端口或 `nginx.quickstart.conf` 访问 `/actuator/prometheus` 返回 401/403/404。

---

## 7. 向 P1–P3 演进的衔接点

* **P1（OpenTelemetry Tracing）**：由于 P0 已使用 W3C 32 位 hex `traceId` 与 Micrometer `ObservationRegistry`，P1 只需引入 `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp`，将 `TraceIdFilter` 切换为读取 OTel `Tracer.currentSpan()` 即可自动将所有 `bi.query.*`、`gen_ai.*` 转为分布式 Span 树，**零指标重命名、零日志格式变更**。
* **P2（前端 RUM & 运维套件）**：前端已在请求层消费 `X-Trace-Id`，P2 补充 `traceparent` 主动生成、`ErrorBoundary.componentDidCatch` 上报及 `deploy/observability/`（Prometheus + Loki + Tempo + Grafana 预置看板）。
* **P3（产品内可观测）**：将 `llm_usage`、慢查询汇总与 `bi.question.unclear` 聚合视图引入租户管理台。
