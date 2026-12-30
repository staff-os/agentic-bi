# 总体架构设计

> **项目定位**：基于可演进语义本体的企业级 AI 数据智能体（Agentic BI）。
>
> **核心铁律**：大模型只产出受控语义协议 `semq/v1`，永不直接拼接和执行物理 SQL；所有口径展开、表关联、时间解析、权限过滤、脱敏与方言编译均由确定性引擎完成；多步骤分析结论须经物理隔离的独立审查模块核验后方可交付。

---

## 1. 架构目标与设计原则

1. **确定性优先于生成自由度**：LLM 负责自然语言到语义意图/协议的映射以及结论润色，数字计算、口径过滤、权限下推和 SQL 生成全部交由确定性编译引擎执行。
2. **错误执行率零容忍**：在语义不明确、指标口径冲突、对比期缺数据或数据集不确定时，系统必须触发澄清或显式警告，不得静默猜数。
3. **默认按租户与用户视角运行**：所有面向用户的查询、目录、看板、血缘、归因与定时报告均在调用者（或收件人）的 `Scope`（租户、角色、用户组、密级、行级属性）下运行，管理员角色不得跨租户。
4. **物理隔离审查**：分析结论的事实核查由独立模块 `bi-review` 完成，编译期即阻断其对 Agent、查询引擎和数据库的访问，只对照报告声明与结构化证据表进行数值与日期核对。
5. **可演进语义本体**：语义层不仅静态配置，还能通过自动建模、值域画像、生产 SQL 规则抽取、编辑 Diff 反馈飞轮、词义治理与已验证问句持续沉淀，且一切演化变更必须先入草稿并经审批发布。

---

## 2. 系统总体分层

```mermaid
flowchart TB
    subgraph FE["前端工作台 (frontend: React 19 + HeroUI v3 + Tailwind v4 + ECharts 6)"]
        UI_Chat["双栏研报问数工作台<br/>ChatView / ResearchArtifactPane"]
        UI_BI["自助分析与交互式看板<br/>AnalysisWorkbench / DashboardsView"]
        UI_Gov["建模 / 指标 / 血缘 / 权限 / 监控 / 系统管理"]
    end

    subgraph API["应用与治理层 (backend/bi-app: Spring Boot 4 / Java 21)"]
        SEC["安全与治理<br/>JWT / OIDC / StaffOS / RateLimit / Audit"]
        WEB["REST API & SSE & MCP Streamable HTTP<br/>*Controller"]
        INTEL["智能与治理编排<br/>Discovery / Impact / Lineage / HintGovernance / OntologyEnrichment"]
        JOBS["分布式定时任务 (ShedLock)<br/>Freshness / Monitor / Report / Snapshot / GraphSync"]
        STORE["持久化存储 (JDBC + Flyway V1~V46)"]
    end

    subgraph CORE_BIZ["领域与智能体层"]
        AGENT["快慢双路径 Agent (bi-agent)<br/>IntentRouter / NLQ / ContextPacker / Planner / ToolBox / Evolution"]
        REVIEW["物理隔离审查 (bi-review)<br/>ReviewAgent (零数据/引擎依赖)"]
        DOMAIN["BI 业务域 (bi-domain)<br/>Modeling / Metrics / Analysis / Dashboard / Monitor / Permission / Quality"]
    end

    subgraph ENGINE["确定性语义查询引擎 (bi-engine)"]
        SEMQ["SemQ (semq/v1) 协议解析与绑定<br/>QueryParser / Binder / CaliberTimeline"]
        COMP["Calcite 确定性编译与权限引擎<br/>SemanticCompiler / PermissionEngine / QueryDialect / LineageBuilder"]
        GW["SQL 网关与直连池<br/>SqlGateway / DataSourceService / JdbcAdapter / PoolRetirer"]
        EXEC["执行、缓存与暂存<br/>JdbcQueryExecutor / ResultCache / ResultStore"]
    end

    subgraph ONTOLOGY["语义本体内核 (bi-core)"]
        MODEL["SemanticModel / Dataset / Metric / Dimension / Caliber / RowPolicy / VerifiedQuery"]
        SVC["SemanticRepository / CaliberResolver / SemanticSearch / Tenant View"]
    end

    subgraph DATA["基础设施与外部数据源"]
        META[("元数据库<br/>PostgreSQL + pgvector (开发可用 H2)")]
        GRAPH[("可选图谱存储<br/>Neo4j Query API v2")]
        DW[("企业数仓与文件源<br/>MySQL / PostgreSQL / StarRocks / Doris<br/>SQL Server / ClickHouse / Oracle / Excel & CSV")]
        LLM["外部或本地大模型<br/>OpenAI 兼容 Chat / Embedding"]
    end

    FE -->|"HTTPS / SSE / JSON"| SEC
    SEC --> WEB
    WEB --> AGENT
    WEB --> DOMAIN
    WEB --> INTEL
    JOBS --> DOMAIN
    JOBS --> AGENT
    AGENT --> REVIEW
    AGENT --> ENGINE
    DOMAIN --> ENGINE
    INTEL --> ENGINE
    INTEL --> DOMAIN
    ENGINE --> ONTOLOGY
    DOMAIN --> ONTOLOGY
    AGENT --> ONTOLOGY
    STORE --> META
    INTEL -.-> GRAPH
    GW --> DW
    AGENT -.-> LLM
    INTEL -.-> LLM
```

---

## 3. 后端模块化单体与 ArchUnit 架构边界

后端采用 **Maven 多模块模块化单体**（Spring Boot 4.2.0 + Java 21），共 6 个子模块，模块间依赖严格单向无环，并由 [ArchitectureTest.java](../../backend/bi-app/src/test/java/io/staffos/app/ArchitectureTest.java)（ArchUnit 1.5.1）在每次构建时强制校验。

### 3.1 模块职责总览

| 模块 | 核心包 | 职责 | 关键技术依赖 |
| --- | --- | --- | --- |
| `bi-core` | `io.staffos.common`、`io.staffos.semantic.*` | 领域公共原语（`Scope`、`ErrorCode`、`MaskPattern`）、不可变语义本体模型（`SemanticModel`、`Dataset`、`Metric`、`MetricCaliber`、`Dimension`、`VerifiedQuery`、`TimePartitionBinding`）、租户视图过滤与语义搜索 | 纯 Java 21（零 Web/SQL/Agent 依赖） |
| `bi-engine` | `io.staffos.dialect`、`io.staffos.datasource.*`、`io.staffos.query.*` | `semq/v1` 协议解析、时间与节假日解析、口径切换提示与分段底表编译、Apache Calcite 确定性编译、7 种数据库方言适配、行列级权限与脱敏引擎、只读 `SqlGateway`、多协议 `JdbcAdapter` 与连接池管理、结果缓存与暂存、字段血缘追踪、值域画像与 SQL 规则静态抽取 | Apache Calcite 1.42、HikariCP、多库 JDBC 驱动 |
| `bi-review` | `io.staffos.review` | 分析报告独立审查（数值容差核对、日期范围核对、证据引用完整性、未核验线索降级、归因逻辑重算与可信度定级） | 仅依赖 `bi-core` 公共类与 JDK |
| `bi-agent` | `io.staffos.agent.*`、`io.staffos.skill`、`io.staffos.evolution` | 意图路由（`IntentRouter`）、对话分流（`Dialogue`）、规则+大模型混合 NLQ 解析（`RuleBasedQuestionParser` / `LlmQuestionParser` / `SemanticQueryContextPacker`）、自动选数据集、DAG 归因规划与并发执行、分析工具箱、会话事件流、持续进化沉淀卡片 | Spring AI 2.1、`bi-engine`、`bi-review` |
| `bi-domain` | `io.staffos.modeling`、`metrics`、`analysis`、`dashboard`、`freshness`、`quality`、`monitor`、`permission`、`scheduler`、`graph` | 数据集建模与计算字段、自动建模、指标目录与分级会签治理、自助分析与时序算法（预测/MAD/置换检验）、交互式看板与交叉表/下钻/跳转、更新时效与质量检查、订阅告警与异常跟踪、权限服务、周期报告调度 | `bi-core`、`bi-engine` |
| `bi-app` | `io.staffos.app.*`、`io.staffos.governance.*` | Spring Boot 组装入口、REST/SSE/MCP 控制器、安全认证（本地账号/JWT/OIDC/StaffOS）、Resilience4j 限流与审计切面、JDBC 存储与 Flyway 迁移（V1–V46）、ShedLock 定时任务、pgvector/Neo4j/影响分析/企业血缘中心/概念治理/本体增强编排服务 | Spring Boot 4、Flyway、ShedLock、Resilience4j、SpringDoc |

### 3.2 ArchUnit 强制守护规则

以下 8 条架构红线写入 `ArchitectureTest`，任一破坏将直接导致构建失败：

1. **`REVIEW_IS_ISOLATED`**：`io.staffos.review..` 只能依赖自身、`io.staffos.common..`、`java..` 和 `org.jspecify..`，物理隔绝 Agent、查询引擎与数据源。
2. **`ONLY_THE_ENGINE_TOUCHES_WAREHOUSES`**：`agent`、`skill`、`evolution` 和 `app.web` 禁止直接依赖 `java.sql`、`javax.sql`、`spring.jdbc` 和 `org.apache.calcite`，确保模型与 Web 层永不直触物理 SQL 与数仓。
3. **`SEMANTIC_LAYER_IS_AT_THE_BOTTOM`**：`io.staffos.semantic..` 处于最底层，不得反向依赖 `query`、`agent`、`skill`、`app` 或 Web 层。
4. **`MODULES_DO_NOT_DEPEND_ON_THE_APP`**：所有库模块禁止反向依赖 `io.staffos.app..`。
5. **`NO_MODULE_CYCLES`**：`io.staffos.(*)..` 顶层切片严格无循环依赖。
6. **`CONTROLLERS_STAY_THIN`**：`app.web..` 必须通过服务层调用，禁止直接触碰 `query.exec`、`query.demo`、`datasource.jdbc` 或 `datasource.crypto`。
7. **`READERS_USE_THE_TENANT_VIEW`**：除明确登记的跨租户发布/维护组件外，所有业务代码必须调用 `SemanticRepository.current(scope)` 或 `forTenant(...)`，禁止调用无参 `current()` 读取全租户快照。
8. **`VIEWS_STAY_CLOSED`**：禁止语义层与建模/指标发布模块之外的任何代码调用 `SemanticModel.unfiltered()` 穿透租户过滤视图。

---

## 4. 端到端核心链路

### 4.1 问数与归因链路（快慢双路径）

1. **鉴权与上下文解析**：请求经 `SecurityConfig`（本地 Session Token / JWT / OIDC / StaffOS 网关头）解析为不可变 `Scope`（`tenant`、`user`、`roles`、`groups`、`clearance`、`attributes`），并通过 `RateLimitInterceptor` 限流。
2. **意图分流（`IntentRouter` + `Dialogue`）**：
   - 寒暄、帮助、目录探索、指标口径咨询直接走 `dialogue` 分支，在用户可见目录内回复文字与目录卡片，**不触发任何数仓查询**。
   - 明确数据查询走**快路径**：经 `RoutedParser`（规则引擎 `RuleBasedQuestionParser` + 可选大模型 `LlmQuestionParser` + `SemanticQueryContextPacker` 多路召回）生成 `SemanticQuery`（`semq/v1`），若存在歧义或信息缺失则返回结构化澄清选项，绝不强行执行。
   - 原因剖析（“为什么下滑/上涨”）走**慢路径**：`ReportPlanning` 校验时间范围与对比基线，生成多步 `TaskGraph` DAG，由 `PlanExecutor` 并发调度 `MetricChangeTool`、`DrilldownTool`、`LayeredDrillTool`、`MetricPartsTool`、`EventRecallTool`、`WriteReportTool` 执行，并通过 `SessionEventStore` 以连续序号 SSE 实时推送进度。
3. **确定性编译与执行**：快慢路径的每次取数均进入 `QueryService` → `SemanticCompiler` → `PermissionEngine` → `QueryDialect` → `JdbcQueryExecutor`，附带完整 `Lineage`（字段/规则/指标血缘、口径版本、实际解析日期与权限边界）。
4. **独立隔离审查**：慢路径生成的 `AnalysisReport` 与全部工具产出的 `Evidence`（含 `Period`）移交 `ReviewAgent` 核验。任一数字偏差超出相对容差（默认 `0.5%`）、日期范围与提问不符或事实无证据支撑，审查即判定 `FAIL` 或 `INSUFFICIENT_EVIDENCE`，阻断错误结论输出。

> 详细实现原理见 [语义查询引擎实现原理](semantic-query-engine.md) 与 [快慢双路径 Agent 与独立审查](agent-and-review.md)。

### 4.2 语义建模与持续演进链路

1. **数据源接入与探测**：经 `DataSourceService`（密码由 `SecretCipher` 加密，改主机/端口/用户名即失效）与协议化 `JdbcAdapter` 同步物理表结构，经 `SyncService` 对比影响后入库。
2. **智能建模辅助**：`AutoModeler` 生成字段/关系/指标建议；`FieldValueProfiler` 在敏感列零取样前提下生成脱敏值域画像与兜底值检测；`QueryRuleExtractor` + `RuleValidationGate` 对存量生产 SQL 做纯静态 Calcite AST 规则抽取与三道关校验，采纳后记录 `RuleProvenance` 支持漂移检测。
3. **影响预览与受控发布**：草稿修改可通过 `ImpactService` 做发布前影响分析与试编译（只编译不取数、不发布）；指标口径变更须经试算、提交与双人/分级会签审批，批准后递增语义快照版本并自动失效关联结果缓存。
4. **运行态反馈飞轮**：用户差评修正、分析台修改 AI 初稿产生的脱敏 `SemanticQueryDifference`、脱敏短语信号沉淀为知识缺口与 `SettlementCard`，经治理审批反哺语义本体与已验证问句库。

---

## 5. 多租户、安全与权限体系

| 防线 | 机制与实现 |
| --- | --- |
| **身份认证** | 支持内置本地账号（临时密码首登强制修改、连续失败锁定）、OIDC 单点登录（含外部用户组映射）及 StaffOS 平台网关透传（`StaffosAuthenticationFilter`） |
| **租户隔离** | 语义对象通过 `SemanticOwners` 记录归属租户，部署 YAML 基础模型为共享目录（编辑权由 `BI_PLATFORM_SHARED_EDITOR` 控制）。引擎层与 `SemanticRepository.current(scope)` 双重强制过滤，跨租户不泄露名称或冲突线索 |
| **行级与列级权限** | `PermissionEngine` 编译期将用户/用户组/临时授权（`TimedMembership`）的行级规则（支持等值、排除与限制性 AND 规则）编译为参数化 `WHERE` 谓词下推至 SQL；超密级列按 `MaskPattern` 脱敏或隐藏 |
| **导出与视图管控** | `ExportGuard` 独立控制数据集导出权限与最高可导出密级；无 SQL 查看权限时服务端剥离编译 SQL、物理表列、表达式、JOIN 条件与绑定参数 |
| **只读与防注入** | 全部业务查询使用参数绑定；自定义 SQL 数据集与 `SqlGateway` 经 Calcite 解析并限制只读、禁止危险函数/表函数/文件读取函数；ClickHouse/PostgreSQL 等连接层开启只读参数 |
| **审计与限流** | `@Audited` + `AuditAspect` 记录所有敏感治理与查询动作（不落盘明文密码与业务行）；Resilience4j 按接口类别实施请求限流 |

---

## 6. 存储、多实例与部署拓扑

### 6.1 元数据与演进存储

- **关系型元数据库**：生产使用 **PostgreSQL 16（含 `pgvector` 扩展）**，本地快速体验与单元测试支持嵌入式 **H2**。表结构由 Flyway 统一管理（当前 `V1` 至 `V46`），覆盖数据源、数据集草稿/发布、语义快照（`semantic_snapshot`）、指标口径与会签、看板与版本历史、权限与临时授权、新鲜度与质量检查、告警与异常跟踪、经营报告与发件箱、词义治理、持续学习、值域画像与规则来源（V42）、`SemanticQuery` 编辑 Diff（V43）、对话沉淀卡片（V44）、口径替换关系（V45）与编辑差异处理（V46）。
- **多实例语义同步**：语义发布（数据集、指标、词义、已验证问句）写入 `semantic_snapshot` 并递增修订号，其他 API 实例按修订号轮询刷新内存语义模型，保证集群一致性。
- **分布式定时调度**：`FreshnessJob`、`MonitorJob`、`ReportJob`、`SnapshotRefreshJob`、`ConnectionCheckJob`、`MetricReleaseJob`、`GraphSyncJob` 等统一由 **ShedLock**（JDBC 锁表）保障多实例下仅单节点执行。
- **可选增强组件**：
  - **pgvector**：用于业务词义、指标目录与已验证问句的向量语义检索；未配置 Embedding 服务或数据库不支持时自动降级为词法与本体检索。
  - **Neo4j（Query API v2）**：用于大规模租户的发布前影响分析远端图谱（`BI_GRAPH_MODE=shadow|impact`），图谱仅存不透明节点/边 ID 与用途枚举，不存真实名称、SQL 或业务数据；不可用或校验缺边时自动回退本地实时投影。

### 6.2 容器与部署模式

- **独立体验部署**：`Dockerfile` 的 `web` 目标构建独立前端 Nginx 镜像，直接代理 `/api` 至后端 `bi-api`。
- **平台集成部署**：`web-platform` 目标适配 StaffOS 平台统一网关与 `deploy/docker-compose.yml`（外部 `platform_net` 网络、只读挂载 `deploy/integrations` 外部快照驱动与企业推送配置）。详见 [GHCR 镜像发布与部署](container-publishing.md)。

---

## 7. 前端工作台架构

前端位于 `frontend/`，基于 **React 19 + TypeScript + Vite + HeroUI v3 + Tailwind CSS v4 + ECharts 6** 构建：

- **设计系统**：遵循根目录 [DESIGN.md](../../DESIGN.md) 与 [UI 设计系统与工程防线](ui-design-system.md) 定义的**石墨极简（Monochrome Graphite）**视觉体系，颜色 100% 绑定 `src/styles/tokens.css`，表单布局受 `formGuardrails.test.ts` 自动化回归门禁保护。
- **核心工作区**：
  - **双栏研报问数工作台（`components/chat/`）**：左侧安静对话流 + 零遮挡停靠式 `Composer`（`shrink-0`）；右侧可收起 `ResearchArtifactPane`（归因研报 / 明细数据 / 口径溯源三标签），集成三层渐进式 `CaliberLineageView` 与交互式 `FieldGraph`。
  - **自助分析与看板（`components/analysis/`、`components/dashboard/`）**：拖选分析台（含 `AnalysisWorkbench` 编辑 Diff 自动脱敏上报）、自由画布看板（含交叉表 `PivotTable`、下钻、跨看板跳转、版本历史）。
  - **企业数据治理与血缘中心（`components/workspace/SemanticWorkbench.tsx`、`LogicalViewsPanel.tsx`、`YamlBundlePanel.tsx`、`components/dataset/`、`metric/`、`permission/`、`monitor/`、`LineageCenter.tsx`、`MetricGraph.tsx`）**：新增「语义工作台」主入口（聚合业务域资产概览、只读 AI 建模草案与防重检测 `GET /api/v1/semantic/workbench`、`POST /api/v1/semantic/ai-draft`、独立可复用逻辑视图 `/api/v1/logical-views`（Flyway V69）与声明式语义包 `semantic-bundle/v1` YAML 双向同步 `/api/v1/semantic/yaml/*`）；数据集建模与 `ModelingAdvice`（主表/维表默认过滤下推、值域画像 + SQL 规则抽取采纳）、指标新建防重检测（`POST /api/v1/metrics/check-duplicates`）、ECharts 交互式指标关系拓扑图、全租户企业数据血缘中心与发布模拟、权限/监控/告警/周报/账号/大模型管理。
- **客户端协议与通信**：`src/lib/api.ts` 统一封装 REST 请求与错误处理；`src/lib/sse.ts` 处理基于连续序号的 SSE 实时事件合并与断线重放，防止重复提交与事件乱序。
