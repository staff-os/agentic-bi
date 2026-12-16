# bi-platform：AI 原生商业智能平台（参考实现）

本仓库按设计文档《AI 原生商业智能平台设计方案》实现首个可运行版本：Spring Boot 模块化单体 + React 前端 + Cucumber/Playwright 端到端测试 + CI 质量门禁。

核心原则与设计一致：**模型负责理解与决策，引擎负责计算与权限**。模型只产出语义查询（`sq/1`），由编译器生成 SQL 并注入行列权限；深度分析走“计划 → 人工确认 → DAG 执行 → 隔离审查”的慢路径；对话中的口径与别名经数据管理员确认后才生效。

## 模块

| 模块 | 职责 |
| --- | --- |
| `bi-common` | Scope（租户、角色、行属性、密级）、错误码、ID、有序不可变集合工具 |
| `bi-semantic` | 语义层数据模型（域、数据集、指标、口径版本、维度、事件、已验证查询）、YAML 加载、口径治理与影响分析、检索 |
| `bi-query-engine` | 语义查询协议解析、时间解析（自然/财年）、语义编译（跨数据集、同环比、小计、半可加、派生指标）、权限注入、三种方言（H2/PostgreSQL/StarRocks）、结果缓存与存储、SQL 网关（Calcite 解析 + 表改写注入行策略）、演示数仓 |
| `bi-datasource` | 数据源接入：连接类型、连接参数白名单校验与 JDBC URL 生成、密码 AES-GCM 加密、分类报错的连接测试、只读连接池、元数据同步（增删改统计）、表数据预览 |
| `bi-modeling` | 数据集建模：建表时推断字段角色/显示名/敏感级别/维度，星型关联建议与检查（键唯一性、匹配率），指标定义与校验，草稿 → 发布到语义层（口径 v1 固定、变更对比、启动时重新加载）、带行级权限与脱敏的预览、指标试算 |
| `bi-dashboard` | 看板：组件（指标卡、折线、柱状、表格、文本）与 12 栅格布局，按种类校验与自动标题，草稿 → 发布与可见范围，时间/维度筛选与点击联动组合到每个组件的语义查询，按查看者权限取数（走结果缓存），筛选可选值受行权限约束，指标被看板引用时参与影响分析 |
| `bi-monitor` | 订阅与告警：看板订阅（每天 / 每周 / 每月，全部或所选组件，带筛选）、指标告警（阈值或同环比，按维度拆分，最多 20 个取值）、按每位收件人自己的权限计算与投递（消息中心 + 邮件发件箱）、去重、试运行、连续 5 次失败自动暂停、运行记录、消息中心与未读数，告警规则参与指标影响分析 |
| `bi-skill-hub` | 四层技能库（meta / atomic / composite / scenario），`SKILL.md` 前置元数据加载与一致性校验 |
| `bi-review` | 隔离审查 Agent：逐个核对报告中的数字与证据，只依赖 `bi-common` |
| `bi-agent-runtime` | 意图路由、问句解析（规则 + 可选 LLM）、计划器、DAG 执行（虚拟线程）、分析工具、图表建议、会话事件 |
| `bi-evolution` | 口径/别名沉淀卡片：识别、确认、回放验证、发布、回滚 |
| `bi-scheduler` | 订阅报告：cron 调度、补跑合并、审查不通过则扣发 |
| `bi-governance` | JWT 资源服务器 → Scope、审计切面、按用户限流、资源配额、统一错误体 |
| `bi-app` | 启动模块：装配、Flyway、JDBC 存储（会话、事件、审计、发件箱、数据源、数据集、看板、订阅与告警、消息、用户目录）、REST + 可重放 SSE、ShedLock 定时任务 |
| `bi-web` | React + TypeScript + ECharts 前端：问数、看板、订阅与告警、消息中心、计划确认、报告与审查、指标目录、数据源、数据集建模、口径治理 |
| `e2e` | Cucumber + Playwright 端到端测试 |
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

用 `sam` 打开「数据源」：内置的「演示数仓」已同步好表结构；点「新建数据源」可选 MySQL / PostgreSQL / StarRocks / Doris，dev 配置下还可选「H2 内存库」，数据库填 `warehouse`、用户名 `sa` 即可接入演示数仓的副本。

可以试试：“上周各大区GMV”、“近8周GMV趋势”、“为什么上周华东GMV下滑了”（演示数据在上周植入了华东直播渠道的下滑和对应的业务事件）、“华东一区就是华东”（生成别名沉淀卡片）。

## 数据源配置

| 配置 | 说明 |
| --- | --- |
| `bi.datasource.secret-key` / `BI_DATASOURCE_SECRET_KEY` | 加密数据源密码的 AES-256 密钥（Base64，32 字节）。生产必须设置，不要存进数据库；更换密钥后已保存的密码需重新填写 |
| `bi.datasource.blocked-hosts` | 禁止连接的主机名或 IP（默认含云厂商元数据地址）；`block-link-local` 默认拒绝 169.254.0.0/16 |
| `bi.datasource.allow-embedded` | 是否提供「H2 内存库」类型，只在 dev / e2e 打开 |
| `bi.datasource.max-tables` / `preview-rows` | 单次同步的表数上限（默认 5000）；预览行数（默认 50） |
| `bi.platform.warehouses` | 部署配置的内置数据源，界面只读，可测试与同步 |

数据源只对数据管理员与平台管理员开放。连接参数只接受各类型白名单内的项，MySQL 的本地文件读取、自动反序列化、多语句会被强制关闭。预览只能读已同步的表，语义层中标记为高于当前用户密级的列会被脱敏；新建、修改、测试、同步、预览都会写入审计日志。

## 质量门禁

| 门禁 | 命令 | 规则 |
| --- | --- | --- |
| 格式 | `./mvnw spotless:apply -pl '!bi-bom,!.'` / `npm run format` | google-java-format；Prettier |
| 静态检查 | `./mvnw verify` | Checkstyle（0 违规）、SpotBugs（Max/Medium，0 缺陷）、JSpecify 空安全注解 |
| 单元与快照 | `./mvnw verify` | 黄金 SQL 快照（三种方言，`-Dgolden.update=true` 重新生成）、OpenAPI 契约快照（`-Dcontract.update=true`） |
| 架构 | `ArchitectureTest` | 审查隔离、只有查询引擎接触 JDBC/Calcite、语义层在最底层、无循环依赖、控制器不越层 |
| 覆盖率 | JaCoCo / Vitest | 每个模块行覆盖率 ≥ 70%；前端 `src/lib` 行 ≥ 80%、分支 ≥ 70% |
| 集成 | `./mvnw verify -Pci` | 额外运行 `@Tag("docker")` 的 Testcontainers 测试（PostgreSQL 元数据库、MySQL / PostgreSQL 数据源接入） |
| 不得新增 | `node scripts/no-new-violations.mjs origin/main` | `@SuppressWarnings`、`@Disabled`、`eslint-disable`、`: any`、`@ts-*`、`@skip` 等只减不增 |
| 端到端 | `cd e2e && npm run e2e` | `@smoke` + `@core`；选中 0 个场景即失败 |
| 无障碍 | `cd e2e && npm run e2e:accessibility` | axe WCAG 2.1 AA，夜间运行 |
| 密钥 | gitleaks（`.gitleaks.toml`） | 仅放行本地配置里的一次性签名密钥 |

CI：`.github/workflows/ci.yml` 按改动路径只跑受影响的通道，最后由 `result` 汇总成一个必需检查；`nightly.yml` 跑无障碍扫描与依赖审计。

## 数据集建模

数据管理员在「数据集」页从已同步的表新建数据集：选一张主表（事实表），平台按字段类型、注释和命名推断时间、维度、度量和标识字段，疑似个人信息（手机号、证件号等）标为机密的标识字段；再以多对一方式关联维表，关联后立即检查维表键是否唯一和主表匹配率。指标支持求和、计数、去重计数、平均、最大、最小和比率，可加口径条件，并能按天试算最近 7 天。

发布前会重新检查关联和整个语义模型：维表键重复、字段在数据源中已不存在、指标标识与已有指标冲突等会阻止发布，匹配率低于 95% 等只作提醒。发布后指标以口径 v1 进入语义层，问数和指标目录立刻可用；之后修改已发布指标的计算方式要到「口径治理」走评审。代码仓库 YAML 中定义的数据集在界面上只读。设计见 [docs/design/dataset-modeling.md](docs/design/dataset-modeling.md)。

## 看板

分析师在问数里把回答「添加到看板」，或在看板编辑页用一句话描述生成组件（指标卡、折线图、柱状图、表格、文本），再按 12 栅格调整宽高和顺序。看板可设一个时间筛选器和最多 5 个维度筛选器：组件勾选「跟随看板时间」后使用看板的时间范围，维度筛选只作用于指标所在数据集带有该维度的组件，其余组件标注「不受该筛选影响」。点击图表或表格中的维度值会联动其他组件，被点击的组件保留全部取值以便继续切换。

看板先存草稿，发布后按「仅自己 / 全员可见」共享；查看者看到的是按各自行权限和密级计算的数字，看不到的指标在该组件内说明原因，其他组件照常显示。只有创建人和平台管理员能编辑，只读角色（viewer）只能查看。指标被看板引用时，口径治理的影响分析会列出这些看板，删除其指标仍被引用的数据集会被拒绝。设计见 [docs/design/dashboards.md](docs/design/dashboards.md)。

## 订阅与告警

在已发布的看板上点「订阅」，选择周期（每天 / 每周几 / 每月几日，北京时间）、全部或部分组件、收件人和渠道（消息中心、邮件）；订阅会带上看板当前的筛选。指标卡的「⋯」菜单里可「设置告警」，也可在「订阅与告警」页新建：选指标和检查周期（每天看昨天、每周一看上周、每月 1 日看上月），条件为阈值或同环比变化，可加维度条件并按一个维度拆分，保存前可「试运行」看每个取值是否会触发（不发消息）。

每次运行按每位收件人自己的行权限和密级分别计算：同一份订阅，华东分析师只看到华东、华南分析师只看到华南，看不到的组件或指标在消息里说明原因或跳过该收件人。告警消息带「分析原因」，点击后在问数里直接提问「为什么上周华东GMV下滑了」并生成归因计划。同一周期同一取值只提醒一次；连续 5 次运行失败会自动暂停并通知创建人。收件人需要在近 30 天内登录过平台（用户目录在每次登录后更新）。只读角色（viewer）能收消息，但不能新建订阅或告警。设计见 [docs/design/subscriptions-alerts.md](docs/design/subscriptions-alerts.md)。

## 与设计文档的差异（v1）

- Spring Boot **4.2**（设计写 3.x）：Jackson 3（`tools.jackson.*`）、Spring Security 7、Spring AI 2.1。
- 流式接口用 Spring MVC `SseEmitter` + 虚拟线程，未用 WebFlux；事件存表，按 `Last-Event-ID` 重放。
- 语义模型存于内存、从 YAML 加载（`bi.platform.semantic-models`）；Neo4j/pgvector 存储与向量检索未接入，检索为同义词与字面匹配。
- 问句解析默认规则解析器；`bi.platform.llm.enabled=true` 且存在 Spring AI `ChatClient` 时改用 LLM 解析器（失败回退规则解析）。
- 小计（rollup subtotal）暂不支持，只支持总计。
- MCP Server 未实现；Python 分析沙箱未实现（SQL 网关作为探索式查询入口）。
- 数据源：已支持 MySQL、PostgreSQL、StarRocks、Doris（MySQL 协议）；SQL Server、Oracle、ClickHouse、Hive、MaxCompute、文件上传与 API 在类型列表中显示为“即将支持”。元数据同步在请求内同步执行（上限 5000 张表），尚无定时同步；预览脱敏依据语义层中登记的物理表列，指向同一数据库的另一个数据源不会继承这些标记。
- 数据集建模只支持星型（主表 + 多对一 / 一对一维表），不支持一对多关联、计算字段、自定义 SQL 数据集和跨数据源关联；维度取值采集保留出现最多的 200 个。
- 看板：每个看板最多 30 个组件；组件只支持固定的几种宽度（1/4、1/3、1/2、2/3、整行）和三档高度，不支持自由拖拽；尚无定时刷新、导出整张看板（单个组件可导出 CSV）、全屏展示和移动端布局；联动只在同一看板内，不跳转到其他看板。
- 订阅报告写入发件箱表 `report_outbox`，邮件/IM 投递由外部中继负责。
- 订阅与告警：最短周期为每天一次；只有消息中心和邮件两种渠道（邮件写入发件箱，不带截图或附件），没有 IM / Webhook；告警只有单一条件（阈值或同环比），只能按一个维度拆分，没有统计异常检测；每人每类最多 20 条，每条最多 50 位收件人；消息保留 90 天，运行记录每条保留最近 100 次。
