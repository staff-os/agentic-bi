# bi-platform：AI 原生商业智能平台（参考实现）

本仓库按设计文档《AI 原生商业智能平台设计方案（借鉴 QwenPaw）》实现首个可运行版本：Spring Boot 模块化单体 + React 前端 + Cucumber/Playwright 端到端测试 + CI 质量门禁。

核心原则与设计一致：**模型负责理解与决策，引擎负责计算与权限**。模型只产出语义查询（`sq/1`），由编译器生成 SQL 并注入行列权限；深度分析走“计划 → 人工确认 → DAG 执行 → 隔离审查”的慢路径；对话中的口径与别名经数据管理员确认后才生效。

## 模块

| 模块 | 职责 |
| --- | --- |
| `bi-common` | Scope（租户、角色、行属性、密级）、错误码、ID、有序不可变集合工具 |
| `bi-semantic` | 语义层数据模型（域、数据集、指标、口径版本、维度、事件、已验证查询）、YAML 加载、口径治理与影响分析、检索 |
| `bi-query-engine` | 语义查询协议解析、时间解析（自然/财年）、语义编译（跨数据集、同环比、小计、半可加、派生指标）、权限注入、三种方言（H2/PostgreSQL/StarRocks）、结果缓存与存储、SQL 网关（Calcite 解析 + 表改写注入行策略）、演示数仓 |
| `bi-skill-hub` | 四层技能库（meta / atomic / composite / scenario），`SKILL.md` 前置元数据加载与一致性校验 |
| `bi-review` | 隔离审查 Agent：逐个核对报告中的数字与证据，只依赖 `bi-common` |
| `bi-agent-runtime` | 意图路由、问句解析（规则 + 可选 LLM）、计划器、DAG 执行（虚拟线程）、分析工具、图表建议、会话事件 |
| `bi-evolution` | 口径/别名沉淀卡片：识别、确认、回放验证、发布、回滚 |
| `bi-scheduler` | 订阅报告：cron 调度、补跑合并、审查不通过则扣发 |
| `bi-governance` | JWT 资源服务器 → Scope、审计切面、按用户限流、资源配额、统一错误体 |
| `bi-app` | 启动模块：装配、Flyway、JDBC 存储（会话、事件、审计、发件箱）、REST + 可重放 SSE、ShedLock 定时任务 |
| `bi-web` | React + TypeScript + ECharts 前端：问数、计划确认、报告与审查、指标目录、口径治理 |
| `e2e` | Cucumber + Playwright 端到端测试（结构参照 agent-studio） |
| `bi-api-contract` | 已评审的 OpenAPI 契约快照 |

## 本地运行

需要 JDK 21、Node 24+。

```bash
# 后端（dev 配置：H2 元数据库 + 生成的演示数仓 + 演示账号）
./mvnw -q install -DskipTests -Dquality.skip=true
java -jar bi-app/target/bi-app.jar --spring.profiles.active=dev

# 前端（另开终端，代理 /api 到 8080）
cd bi-web && npm install && npm run dev
```

打开 http://localhost:5173 ，选择演示账号：`alice`（华东分析师）、`bob`（华南分析师）、`sam`（数据管理员，可见供应链域与 SQL）、`guest`（访客）。

可以试试：“上周各大区GMV”、“近8周GMV趋势”、“为什么上周华东GMV下滑了”（演示数据在上周植入了华东直播渠道的下滑和对应的业务事件）、“华东一区就是华东”（生成别名沉淀卡片）。

## 质量门禁

| 门禁 | 命令 | 规则 |
| --- | --- | --- |
| 格式 | `./mvnw spotless:apply -pl '!bi-bom,!.'` / `npm run format` | google-java-format；Prettier |
| 静态检查 | `./mvnw verify` | Checkstyle（0 违规）、SpotBugs（Max/Medium，0 缺陷）、JSpecify 空安全注解 |
| 单元与快照 | `./mvnw verify` | 黄金 SQL 快照（三种方言，`-Dgolden.update=true` 重新生成）、OpenAPI 契约快照（`-Dcontract.update=true`） |
| 架构 | `ArchitectureTest` | 审查隔离、只有查询引擎接触 JDBC/Calcite、语义层在最底层、无循环依赖、控制器不越层 |
| 覆盖率 | JaCoCo / Vitest | 每个模块行覆盖率 ≥ 70%；前端 `src/lib` 行 ≥ 80%、分支 ≥ 70% |
| 集成 | `./mvnw verify -Pci` | 额外运行 `@Tag("docker")` 的 Testcontainers PostgreSQL 测试 |
| 不得新增 | `node scripts/no-new-violations.mjs origin/main` | `@SuppressWarnings`、`@Disabled`、`eslint-disable`、`: any`、`@ts-*`、`@skip` 等只减不增 |
| 端到端 | `cd e2e && npm run e2e` | `@smoke` + `@core`；选中 0 个场景即失败 |
| 无障碍 | `cd e2e && npm run e2e:accessibility` | axe WCAG 2.1 AA，夜间运行 |
| 密钥 | gitleaks（`.gitleaks.toml`） | 仅放行本地配置里的一次性签名密钥 |

CI：`.github/workflows/ci.yml` 按改动路径只跑受影响的通道，最后由 `result` 汇总成一个必需检查；`nightly.yml` 跑无障碍扫描与依赖审计。

## 与设计文档的差异（v1）

- Spring Boot **4.2**（设计写 3.x）：Jackson 3（`tools.jackson.*`）、Spring Security 7、Spring AI 2.1。
- 流式接口用 Spring MVC `SseEmitter` + 虚拟线程，未用 WebFlux；事件存表，按 `Last-Event-ID` 重放。
- 语义模型存于内存、从 YAML 加载（`bi.platform.semantic-models`）；Neo4j/pgvector 存储与向量检索未接入，检索为同义词与字面匹配。
- 问句解析默认规则解析器；`bi.platform.llm.enabled=true` 且存在 Spring AI `ChatClient` 时改用 LLM 解析器（失败回退规则解析）。
- 小计（rollup subtotal）暂不支持，只支持总计。
- MCP Server 未实现；Python 分析沙箱未实现（SQL 网关作为探索式查询入口）。
- 订阅报告写入发件箱表 `report_outbox`，邮件/IM 投递由外部中继负责。
