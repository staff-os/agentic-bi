<div align="center">

# agentic-bi（智析 BI）

**AI 原生商业智能平台 · 模型负责理解与决策，引擎负责计算与权限**

[![CI](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml/badge.svg)](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-ai)
[![React](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

**简体中文** · [English](./README_EN.md)

</div>

---

> **An open-source Agentic BI platform powered by a unified semantic layer and verification agents** — models handle intent, planning & attribution; the deterministic engine enforces SQL compilation, metric governance & row/column security.

**agentic-bi（智析 BI）** 基于 Spring Boot 4（Java 21）模块化单体与 React 19 + TypeScript + HeroUI v3 + ECharts 6 构建，将「自然语言问数、深度异动归因、自助分析、交互看板、按人算权订阅告警、指标口径治理、行列级安全」统一在**确定性语义层**之上：

- **绝不让 LLM 裸写 SQL**：大模型只产出受约束的语义查询协议（`sq/1`），由 Apache Calcite 语义编译器统一生成多方言 SQL 并强制注入行级权限、列级脱敏与密级控制。
- **快慢双路径智能分析**：日常取数走多轮对话快路径（上下文追问、歧义澄清、口径溯源）；复杂异常归因走 **「计划生成 → 自动并发执行并展示进度 → 隔离审查 Agent 逐数核验」** 的慢路径，审查不通过不直接放行。
- **问数澄清** 解析器检查指标前后的业务要求。例如库存只按件统计时，问“上周期末库存金额”会先说明单位冲突，点选改问后才查询件数。见[问数评测集](docs/design/question-evaluation.md)。
- **零门槛本地开箱体验**：内置演示数仓与 5 个角色账号，**不配置任何大模型 API Key 也能完整体验**全部问数、归因、看板与治理闭环。

<p align="center">
  <img src="docs/assets/screenshot-caliber-lineage.jpg" alt="agentic-bi 双栏问数与隔离审查、口径溯源" width="96%" />
  <br />
  <em>双栏研报与隔离审查、口径溯源：左侧呈现自然语言问数结论、趋势图表与推荐追问；右侧「口径溯源」三层递进展示已确权的指标口径定义（<code>gmv@v2</code>）、实际取数时间窗与新鲜度、字段级物理表列溯源矩阵，以及已注入行列级权限的可展开编译 SQL</em>
</p>

---

## 为什么是 agentic-bi？

| 维度 | 传统 BI | 普通 Text-to-SQL 工具 | **agentic-bi（智析 BI）** |
| --- | --- | --- | --- |
| **SQL 生成与口径一致** | 人工写表/写 SQL，易重复造轮子 | LLM 直接拼 SQL，口径易漂移、易幻觉 | **LLM 只产 `sq/1` 语义查询**，编译器按版本化指标口径生成确定性 SQL |
| **复杂异动归因** | 人工层层下钻，耗时长 | 单轮问答，难以多步拆解与交叉印证 | **计划 → 自动执行与进度跟踪 → 隔离审查 Agent 逐数核验** |
| **行级权限与敏感脱敏** | 分散在报表层或视图层 | 容易被 Prompt 绕过或漏加过滤条件 | **编译期强制下推**，对问数、看板、自助分析、订阅告警、SQL 网关一致生效 |
| **指标治理与变更影响** | 缺乏评审与影响评估 | 无口径版本与变更管控 | **双人评审 + 近 8 周试算对比 + 引用影响分析 + 一键回滚** |
| **知识沉淀与自演化** | 靠文档口口相传 | 对话结束即流失 | 对话中自动识别业务别名与口径习惯，**管理员确认并回放验证后生效** |
| **开箱体验** | 部署与建模成本高 | 需先配外部库与 API Key | **一键脚本 / Docker 零配置体验**，内置演示数仓与 5 套角色账号 |

---

## 1 分钟快速启动（Quick Start）

### 方式一：本地一键启动（推荐）

环境要求：**JDK 21+**、**Node.js 24+**。脚本会自动完成首次编译、依赖安装并同时拉起前后端（`Ctrl+C` 一键同时停止）：

```powershell
# Windows (PowerShell)
.\scripts\start.ps1
```

```bash
# macOS / Linux
./scripts/start.sh
```

> 常用参数：`-Rebuild` / `--rebuild`（强制重新编译后端）、`-NoBrowser` / `--no-browser`（不自动打开浏览器）。启动后访问 **http://localhost:5173**。

### 方式二：Docker 一键体验（无需安装 JDK / Node）

无需配置 `.env` 或外部数据库，直接拉起带内置演示数仓的独立体验环境：

```bash
docker compose -f docker-compose.quickstart.yml up --build
```

启动完成后打开 **http://localhost:8080** 即可体验（如需更换端口，可设置 `AGENTIC_BI_PORT=3000`）。

### 内置账号（账号密码登录）

系统提供正式的账号密码登录入口（`POST /api/v1/auth/login`，BCrypt 加密存储于 `local_account` 表，支持 `POST /api/v1/auth/password` 修改本人密码）。本地 / 演示环境默认初始密码为 **`Admin@123456`**（可通过环境变量 `BI_AUTH_BOOTSTRAP_PASSWORD` 自定义）：

| 账号 | 角色 | 数据范围 / 权限 | 推荐体验场景 |
| --- | --- | --- | --- |
| **`admin`** | 系统管理员 | 全部权限与无行限制（密级 3） | 独立部署默认超级管理员账号 |
| **`sam`** | 数据管理员 | 华东 / 华南 / 华北、供应链域、SQL 查看、建模与口径治理（密级 2） | **默认推荐**：归因分析、多轮问数、指标评审、数据源与星型建模 |
| **`alice`** | 华东分析师 | 行级权限限定 `area = 华东`（密级 1） | 对比行级权限隔离、看板下钻、自助分析 |
| **`bob`** | 华南分析师 | 行级权限限定 `area = 华南`（密级 1） | 与 `alice` 对比同一看板/订阅下看到的区域数据差异 |
| **`ada`** | 平台管理员 | 无行限制，拥有「数据权限」管理页（密级 3） | 配置行规则与列脱敏、**以任意用户身份模拟预览数据** |
| **`guest`** | 访客 | 只读角色 `viewer`，仅华东公开字段（密级 0） | 体验只读权限与敏感列屏蔽 |

平台管理员在「企业 → 系统管理 → 账号管理」新增、停用账号，调整角色和密级，重置密码或解除锁定。新账号使用只显示一次的临时密码，首次登录须修改。连续输错密码会暂时锁定账号。企业身份系统可通过 OIDC 接入，登录页随之出现单点登录按钮。配置与升级说明见[账号与登录](docs/design/accounts-and-sign-in.md)。

### 3 分钟体验 4 个高光场景

1. **深度异动归因 + 隔离审查**：用 `sam` 登录，提问 **「为什么上周华东GMV下滑了」** → 观察 5 步 DAG 自动定位华东直播渠道下滑、关联运维事故单 `INC-2041`，并通过底部 `bi-review` 隔离审查核验。
2. **多轮问数 → 自助分析 / 看板**：新建任务提问 **「近8周GMV趋势」** → 点击推荐追问 **「按大区拆开」** → 点击 **「在分析中打开」** 或 **「添加到看板」**，体验对话与传统 BI 的无缝流转。
3. **对话沉淀业务别名**：提问 **「华东一区就是华东」**，自动生成别名沉淀卡片，经数据管理员确认后生效。
4. **行列级权限模拟预览**：切换账号 `ada`（可点击右上角月亮图标切换深色主题）→ 进入 **「企业 → 数据权限 → 权限预览」** → 选择 `alice` 与数据集 `交易渠道日汇总`，直观查看行策略、敏感手机号列禁止查看与真实取数结果。

### 从找数据开始问数

直接问「有哪些可用的数据集」，展开「查看指标」了解口径，或点「使用此数据集」把它加入输入框的限定范围。也可以问「我想了解公司的销售情况，有什么数据可以看」「GMV 怎么计算」「它支持哪些维度」，再问「那上周各渠道呢」。一句话里也能先解释口径再取数，例如「解释一下 GMV 的口径，再看看最近一个月的趋势」。详见[问数对话分流](docs/design/dialogue-routing.md)。

### 接入自己的大模型（可选）

管理员在「企业 → 系统管理 → 大模型管理」新增模型，选择供应商，填写显示名称、模型 ID、API 地址和密钥。点击「测试连接」，保存后再指定问数默认模型、归因默认模型和失败时使用的备用模型。页面配置按租户保存，不需要设置 BI_PLATFORM_LLM_ENABLED 或重启服务。未配置时使用本地规则引擎。

在问数输入框底部可切换模型。默认按问题类型选择，也可以指定当前会话的模型或仅使用规则引擎。实际解析方式显示在回答上方。详见[模型管理和切换](docs/design/model-management.md)。
**可选的部署级模型**。默认构建内置兼容 Chat Completions 的客户端，无需修改 Maven 依赖。服务端启动前设置以下环境变量。地址可填写服务根地址、以 /v1 结尾的地址或完整的 /chat/completions 接口。密钥通过服务端环境注入，内网免鉴权服务可留空。

~~~bash
export BI_PLATFORM_LLM_ENABLED=true
export BI_LLM_BASE_URL=http://127.0.0.1:8000/v1
export BI_LLM_MODEL=your-model
export BI_LLM_API_KEY=your-api-key
export BI_LLM_TIMEOUT_SECONDS=25
~~~

启用前确认模型服务允许接收问题、授权的语义目录和追问所需的上轮条件。模型调用失败或输出校验不通过时使用规则解析。已有 Spring AI 集成可以保留自定义 ChatClient.Builder。详见[多轮问数](docs/design/multi-turn-qa.md)。

---

## 核心界面预览

| AI 多轮问数与趋势洞察 | 自助分析台（跨集兼容性校验 + 自动推荐图表） |
| :---: | :---: |
| ![AI 多轮问数与趋势洞察](docs/assets/screenshot-nlq.png) | ![自助分析台](docs/assets/screenshot-analysis.png) |
| **企业级指标目录与口径治理（v2 溯源 + 近 8 周走势）** | **深色主题 · 行列级权限与身份模拟预览** |
| ![企业级指标目录与口径治理](docs/assets/screenshot-metrics.png) | ![深色主题数据权限预览](docs/assets/screenshot-permissions-dark.png) |

---

## 系统架构

<p align="center">
  <img src="docs/assets/architecture.svg" alt="agentic-bi 系统架构图" width="100%" />
</p>

架构规则由 `ArchitectureTest`（ArchUnit）在每次 CI 构建中强约束：**隔离审查模块 `backend/bi-review` 编译期仅依赖 `bi-core`（ArchUnit 进一步限定仅访问 `io.staffos.common..`）**、**仅 `backend/bi-engine` 接触 JDBC / Apache Calcite**、**语义层处于最底层且全局无循环依赖**。

### 模块一览

Java 后端统一收拢在 `backend/` 目录下，按架构边界划分为 6 个高内聚 Maven 模块：

| 模块 | 内部包 | 职责 |
| --- | --- | --- |
| `backend/bi-core` | `io.staffos.common`, `io.staffos.semantic` | 核心底座与语义层：Scope（租户、角色、行属性、密级）、错误码、ID、脱敏工具；语义层数据模型（域、数据集、指标、口径版本、维度、事件、已验证查询）、YAML 加载、口径治理与影响分析、检索 |
| `backend/bi-engine` | `io.staffos.query`, `io.staffos.datasource` | 查询引擎与数据源：`sq/1` 语义查询解析与编译（跨数据集、同环比、半可加、派生/复合指标）、权限注入、多方言（H2 / PostgreSQL / MySQL / StarRocks / SQL Server / ClickHouse）、结果缓存、Calcite SQL 网关、演示数仓；数据源连接白名单校验、AES-GCM 凭据加密、只读连接池、元数据同步与表预览 |
| `backend/bi-review` | `io.staffos.review` | 隔离审查 Agent：逐个核对报告中的数字与证据，编译期隔离引擎与 Agent 实现，仅依赖 `bi-core` |
| `backend/bi-agent` | `io.staffos.agent`, `io.staffos.skill`, `io.staffos.evolution` | 智能分析与知识演化：意图路由、问句解析（规则 + 可选 LLM）、多轮追问与澄清、归因计划器、虚拟线程 DAG 执行、图表建议、四层技能库（`SKILL.md`）与口径/别名沉淀回放 |
| `backend/bi-domain` | `io.staffos.modeling`, `io.staffos.metrics`, `io.staffos.analysis`, `io.staffos.dashboard`, `io.staffos.monitor`, `io.staffos.permission`, `io.staffos.freshness`, `io.staffos.scheduler` | BI 核心业务域：数据集建模（字段推断、星型关联、计算/分组字段）、指标双人评审与口径试算、自助分析、交互看板（联动/下钻/整板导出 Excel）、按人算权订阅与告警、行列级数据权限与模拟预览、数据新鲜度探测与报告调度 |
| `backend/bi-app` | `io.staffos.app`, `io.staffos.governance` | 启动装配与平台治理：Spring Boot 入口、JWT / StaffOS BFF 认证、审计切面、按用户限流、资源配额、Flyway 迁移、JDBC 存储、REST + 可重放 SSE、ShedLock 定时任务 |
| `bi-web` | — | React 19 + TypeScript + HeroUI v3 + Tailwind CSS v4 + Lucide Icons + ECharts 6 前端（支持浅色 / 深色 / `blue-nssa` 三套主题） |
| `e2e` | — | Cucumber + Playwright 端到端测试与 axe WCAG 2.1 AA 无障碍扫描 |
| `bi-api-contract` | — | 已评审的 OpenAPI 契约快照 |

---

## 核心功能详解

<details>
<summary><strong>1. 问数工作台 &amp; 多轮问数</strong>（设计见 <a href="docs/design/conversation-workspace.md">conversation-workspace.md</a>、<a href="docs/design/multi-turn-qa.md">multi-turn-qa.md</a>）</summary>

- **限定数据提问** 支持通过 `@` 选择最多 3 份有可用指标的数据集。若所问指标不在范围内，可以取消限定后重问。没有可用指标的数据集仍在「我的数据」展示，并提示如何配置指标和权限。
- **文件问数** 在 CSV、Excel 中存在同名维度时，按当前指标和选定的数据集识别分组。可以直接问「上周城市客流量，按城市拆开」，也可以在上一问后追问「按城市拆开」。
- **经营周报** 在对话中自动生成，完成后可以回看报告与审查记录，无需再次确认。
- **连续归因** 问题明确时自动执行，实时展示计划和进度。执行时可点「停止分析」。结束或停止后，可点「调整计划」增删拆解维度，或点「重新分析」沿用原方案。每次重跑新增一轮，保留原结果。变化不显著时，剩余步骤标记为已放弃，刷新后仍按原计划回放。
- **透明执行与交互**：每条回答展示结论、数据来源、理解为的条件标签（可点 `✕` 删减）、三层字段级口径溯源（指标口径定义、绝对时间窗与行级权限边界、含物理表列与 JOIN 的取数字段矩阵、折叠态编译 SQL 带值预览，并打通慢路径归因研报的分步溯源）与「数据截至」、图表/表格切换，以及 👍/👎 反馈、复制、添加到看板、在分析中打开和收藏（每人最多 50 条常用问题）。
- **多轮追问与歧义澄清**：问完「上周各大区GMV」后接着问「那华南呢」「按省份拆开」「换成订单数」「看环比」，自动继承上文条件并标明变更；支持具体日期（“11月”“12月1日到7日”“双十一”）、排除（“除了华东”）和数值条件（“超过100万的省份”“环比下降超过10%的省份”“高于平均值”“前10%”）；可直接问占比、日均、两个指标的比例（“退款金额占GMV的比例”“GMV除以订单数”）和按季度汇总；问句有歧义，或包含没识别到的词（如“新客”）时，给出选项澄清而不是瞎猜；推荐追问均按当前用户权限预校验。
- **从回答设为告警**：单指标回答可一键打开告警对话框，带入指标、筛选和拆分维度。具体日期、排除、数值条件等告警表达不了的内容会逐条列出，确认后才保存。
- **下载归因报告**：归因研报可存为 Markdown，包含结论、证据、口径、时间范围和数据来源。没有 SQL 查看权限的用户，文件里不含 SQL；报告生成后数据权限有调整时需重新分析。
- **会话搜索**：侧栏可按标题和提问内容查找自己的会话。
- **差评修正与复用**：数据管理员在「口径治理」从差评出发，写出正确问法，核对试算结果后发布为已验证问句。本租户再问同一句时直接使用核对过的理解，按提问人自己的权限取数。口径变更后自动转为待复核，可随时停用。

</details>

<details>
<summary><strong>2. 自助分析台</strong>（设计见 <a href="docs/design/self-service-analysis.md">self-service-analysis.md</a>）</summary>

- 无需提问也能可视化分析：从左侧字段面板点选指标、行维度、列/图例、时间粒度与范围、同环比、筛选、排序、前 N 与合计；不兼容的维度自动灰显并说明原因。
- 自动推荐图表（指标卡、折线、柱状、条形、堆叠柱状、饼图、交叉表、表格），支持点击「只看」「排除」「下钻」与最多 20 步撤销，支持保存、共享给本租户（按打开者各自权限计算）、添加到看板及导出 Excel / CSV。

</details>

<details>
<summary><strong>3. 交互式看板</strong>（设计见 <a href="docs/design/dashboards.md">dashboards.md</a>、<a href="docs/design/dashboard-enhancements.md">dashboard-enhancements.md</a>）</summary>

- 支持问数回答一键「添加到看板」或自然语言生成组件，12 栅格布局，时间/维度筛选与点击联动。
- **自动刷新**（5/15/30/60 分钟，标签页后台暂停，数据版本变化自动失效缓存）、**全屏展示**、**沿语义层维度层级下钻**（面包屑返回，最多 3 层）、**整板导出 Excel**（含说明页与各组件工作表，按导出人权限计算并记审计）及**复制视图链接**。
- **版本历史**：每次发布保留一版，每个看板最多 30 版。创建人和平台管理员可按自己的权限预览旧版本，并恢复到草稿，重新发布后才对其他人生效。

</details>

<details>
<summary><strong>4. 指标管理与口径双人评审</strong>（设计见 <a href="docs/design/metric-management.md">metric-management.md</a>）</summary>

- 指标目录展示白话定义、来源血缘、版本历史、引用影响分析与近 8 周走势。
- 数据管理员修改口径时支持**近 8 周 + 上周按维度拆分的新旧试算对比**；支持分级会签（提交人不能自批），批准后立即生效或按计划生效并通知使用方，支持一键回滚历史版本；支持新建原子指标与复合指标（如 `aov = gmv / order_cnt`）。

</details>

<details>
<summary><strong>5. 数据集建模、计算字段与分组字段</strong>（设计见 <a href="docs/design/dataset-modeling.md">dataset-modeling.md</a>、<a href="docs/design/calculated-fields.md">calculated-fields.md</a>）</summary>

- 从已同步的表（支持按 Schema / 数仓分层折叠树与右侧字段速览）或**自定义只读 SQL（`SELECT` / `WITH` / `UNION`，Calcite 校验与 20 行抽样检查）**创建主表并自动推断时间/维度/度量/敏感字段，支持星型多对一维表关联（维表优先树形选择）与键唯一性/匹配率实时校验。
- **计算字段**：支持方括号引用字段、四则运算（自动防除零）、条件逻辑、文本与日期函数，并可直接在数据源试算 5 个示例值。
- **分组字段**：支持离散取值归组与数值分档，实时预览各组行数；敏感级别自动继承并不低于所引用字段。

</details>

<details>
<summary><strong>6. 订阅告警、数据权限与数据新鲜度</strong>（设计见 <a href="docs/design/subscriptions-alerts.md">subscriptions-alerts.md</a>、<a href="docs/design/data-permissions.md">data-permissions.md</a>、<a href="docs/design/data-freshness.md">data-freshness.md</a>）</summary>

- **按人算权订阅与告警**：同一份看板订阅或指标告警，按每位收件人自己的行权限与密级分别计算；告警消息自带「分析原因」直达归因工作台；支持数据未就绪时自动等待（1/2/4/8 小时）。
- **组合条件与异常波动告警**：一条告警最多 5 个条件，可要求全部满足或任一满足。条件可以是阈值、同环比或异常波动，消息和运行记录会列出成立的条件和正常区间。历史数据不足时不触发，并说明原因。
- 手动检查告警或发送订阅后可直接进入消息中心。运行完成时列表会自动刷新，保留已选的消息类型。
- **行列级权限与脱敏**：用户组与个人授权、行级规则（OR/AND/白名单）、列级脱敏与密级拦截，平台管理员可通过「权限预览」以任意用户身份真实查数并记入审计。
- **数据新鲜度**：支持 `T+N HH:MM` 时效声明与每 10 分钟探测（延迟时每分钟），支持 ETL 回调 `POST /api/v1/freshness/datasets/{key}/updated` 触发缓存失效与待发订阅放行，数据源支持后台同步与按小时、天、周定时同步，自动检查表结构变更影响，并定期检查连接、在持续失败时通知数据管理员。

</details>

---

## 使用第四阶段功能

- SQL Server（2016+）和 ClickHouse（23.8+）可在界面上直接连接，实时查询，没有快照的行数上限，也不需要修改部署配置。SQL Server 账号的默认 Schema 须与填写的一致，ClickHouse 只支持小写表名和列名，见[直连说明](docs/design/direct-sources.md)。
- 企业数据源提供 ClickHouse、Hive、MaxCompute、Oracle、SQL Server 和 REST API 快照导入，支持手动刷新和按来源配置的定时刷新。定时刷新失败时保留原数据，并通知数据管理员。
- 看板订阅、告警和经营周报可推送到企业微信、钉钉、飞书与 Webhook，默认仅发送提醒。周报消息附站内链接，全文需登录后查看。
- 支持部门层级、批量添加、申请审批和行规则复用。手机可切换对话与研报，并快速定位看板组件。

详见[第四阶段部署与使用](docs/design/phase-four.md)。

## 使用第三阶段功能

- 在「企业 → 系统管理 → 大模型管理 → 向量模型（Embedding）」填写 API 地址、模型名和可选密钥，测试通过后保存启用。服务自动识别向量维度，按租户生效，不影响问数或归因模型。见[向量模型配置](docs/design/model-management.md)。

- 在「企业 → 指标目录」开启「语义检索」，尝试输入“下单笔数”。点开指标的「关系图谱」可沿数据集、维度和依赖找到相关指标。
- 在「我的分析」选择指标，展开「时序预测与异常检测」。Java 后端内置计算引擎，本地启动和 Docker 部署均无需独立计算服务。
- 指标目录底部提供 MCP 连接地址。外部助手可查指标、执行语义查询和发起需要人工确认的归因计划。
- [第三阶段配置与使用](docs/design/intelligence.md)包含 pgvector、Neo4j、嵌入服务、Java 时序分析和 MCP 接入说明。
- 数据集发布检查和指标口径评审支持「查看影响范围」，可展开引用路径，并按当前权限对比试编译。默认使用本地依赖，按租户启用 Neo4j 的步骤见[影响分析部署与验收](docs/design/impact.md)。

## 使用第二阶段功能

- 在「我的看板」进入编辑，点击「自由布局」，拖动十字或斜箭头移动和缩放。编辑组件时填写页签名。发布后全屏可轮播多个页签。
- 在「我的分析」选择指标，使用「新增计算字段」设置聚合、窗口或固定粒度计算。设置行列维度并勾选「显示合计」，查询后切换到交叉表，支持转置和小计。
- 含计算字段的分析可「添加到看板」，以表格展示累计、排名和占比等结果。每位查看者按自己的权限重新计算，整板导出包含计算列。计算字段只能在分析台修改。
- 在「指标目录」打开指标，选择「管理指标」转交负责人或上下线。版本页可对比口径。新建指标、修改口径时均可展开「审批与生效时间」。
- 后端升级会执行 Flyway V17。计算范围、权限和时间语义见[第二阶段操作说明](docs/design/phase-two.md)。

## 从自己的文件生成经营周报

1. 在「企业 → 数据源 → 新建数据源 → Excel / CSV 上传」导入 CSV（UTF-8 或 GBK）或 Excel 文件，多个工作表时可选择其一。第一行写列名，日期使用 `YYYY-MM-DD`，带时间时使用 `YYYY-MM-DD HH:mm:ss`。在 `uploaded_data` 预览后新建数据集。
2. 确认业务域、时间列、维度、密级和指标，发布后在问数工作台用 `@` 选中该数据集。归因会校验指标来源并从可查询的维度中选择拆解方向。
3. 在「我的 → 我的订阅 → 经营周报」选择摘要或维度拆解，设置指标、时间、渠道和收件人。可立即运行、暂停、恢复、删除，并按渠道查看投递状态、重试失败的消息。**新建的周报默认按每位收件人自己的数据权限生成，也可以选择按创建者权限生成同一份。升级前的任务维持后者，可在列表中切换。** 看板订阅和指标告警仍按收件人分别计算。
4. 需要实际发信时配置 `BI_SMTP_HOST`、`BI_SMTP_FROM` 等变量。未配置时邮件留在发件箱。启用前请检查历史待发记录并停用同一发件箱的外部中继。推送到企业消息渠道需由部署人员绑定机器人并设置访问地址，见[企业消息](docs/design/phase-four.md#企业消息)。

已有文件可以在数据源详情中追加或覆盖，也可以从管理员指定的目录定期刷新。经营周报未通过审查时，管理员可在「我的订阅 → 经营周报 → 人工复核」查看原因、驳回或批准重新生成。待确认的归因计划支持跨实例领取和重启后继续确认。

详见[文件建模、周报和多实例运行说明](docs/design/report-operations.md)。跨重启保留数据需要持久化元数据库，默认开发环境使用内存库。

指标目录、问数快捷入口和分析字段按当前用户的指标权限展示。周报在召回事件前检查有效权限，避免跨区域引用事故。文件源新建数据集时按数据集隔离自动推断的维度。详见[运行说明](docs/design/report-operations.md)。

## 生产部署与安全配置

### StaffOS Platform 集成与容器化部署

仓库提供面向 StaffOS Platform 的同源部署编排与声明式产品清单，位于 [deploy/](deploy/)：

前后端由 [GitHub Actions](.github/workflows/publish-images.yml) 自动构建并推送至 `ghcr.io/staff-os/agentic-bi-api` 和 `ghcr.io/staff-os/agentic-bi-web`（Linux amd64）。推送 `main` 更新 `main` 镜像，推送 `v*` 标签发布同名版本；也支持手动运行。部署在 `deploy/.env` 中设置统一的 `BI_IMAGE_TAG`，生产建议固定已发布版本或 `sha-完整提交号`。具体权限配置、拉取升级和回退步骤见 [GHCR 镜像发布与部署](docs/design/container-publishing.md)。

```bash
docker compose --env-file deploy/.env -f deploy/docker-compose.yml pull bi-api bi-web
docker compose --env-file deploy/.env -f deploy/docker-compose.yml up -d
```

部署前确认同一提交的 CI 与两个镜像发布任务均成功，并已填写 `deploy/.env`、启动 StaffOS 平台网络。应用文件由镜像提供，不再依赖服务器上的 JAR 或 `dist` 目录；`deploy/integrations` 只读挂载继续保留。

- [deploy/docker-compose.yml](deploy/docker-compose.yml)：独立元数据库（PostgreSQL 16）、后端 `bi-api` 与前端 `bi-web`（Nginx），加入外部网络 `platform_net`，对外统一经 StaffOS `platform-gateway` 暴露。
- [deploy/docker-compose.yml](deploy/docker-compose.yml) 直接使用公开镜像 `pgvector/pgvector:1.0.0-pg16`。部署前请复制 [deploy/.env.example](deploy/.env.example) 为 `deploy/.env` 并替换所有密钥占位符。启用向量索引前请阅读[数据库初始化与升级](docs/design/intelligence.md#pgvector-和-neo4j)。
- [deploy/staffos/product-manifest.yaml](deploy/staffos/product-manifest.yaml)（同步由后端 `GET /.well-known/staffos-manifest.yaml` 提供）：声明产品标识 `bi`（智析 BI）、前端路由 `/apps/bi`、后端路由 `/api/bi`（`stripPrefix: 2`）、入口权限 `bi:entry` 与 4 套角色模板（`bi:viewer`、`bi:analyst`、`bi:steward`、`bi:admin`）。

| StaffOS 集成配置 | 说明 |
| --- | --- |
| `bi.security.staffos.enabled` / `BI_SECURITY_STAFFOS_ENABLED` | 启用 StaffOS 网关 BFF 会话认证（默认 `false`）；未携带 `Bearer` 令牌时校验 `STAFFOS_SID` 与 `X-Platform-*` 头并回查网关 `/auth/me` |
| `bi.security.staffos.gateway-url` / `BI_SECURITY_STAFFOS_GATEWAY_URL` | 内部网关地址（如 `http://platform-gateway:20000`） |
| `bi.security.staffos.product-key` / `BI_SECURITY_STAFFOS_PRODUCT_KEY` | 校验用户授权的产品标识（默认 `bi`） |
| `bi.security.staffos.cache-ttl` / `BI_SECURITY_STAFFOS_CACHE_TTL` | 已校验会话上下文的短期缓存时长（默认 `15s`） |
| `bi.reports.mail-domains` / `BI_REPORT_MAIL_DOMAINS` | 周报可以发往的站外邮箱域名，逗号分隔。只用于按创建者权限生成的周报，且须由管理员批准。不设置则只能发给有账号的用户 |
| `bi.platform.shared-editor` / `BI_PLATFORM_SHARED_EDITOR` | 多租户共用部署时，唯一可以修改共用指标的租户。不设置则任一租户的数据管理员都能改，改动影响所有租户，见[租户归属](docs/design/tenant-ownership.md) |
| `bi.platform.demo.enabled` / `BI_PLATFORM_DEMO_ENABLED` | 是否加载内置演示数仓与语义模型（默认 `false`，演示/验收环境可设为 `true`） |

前端 `bi-web` 基于 HeroUI v3 与 Tailwind CSS v4 语义设计系统（详见 [docs/design/ui-design-system.md](docs/design/ui-design-system.md)），使用相对资源路径（`base: './'`），在 `/apps/<productKey>/` 下自动将 `/api/...` 请求路由至 `/api/<productKey>/api/...`，并通过同源 `postMessage`（频道 `staffos-platform-portal-v1`）与 StaffOS 门户联动浅色 / 深色 / `blue-nssa` 三套主题（同步驱动页面与 ECharts 主题）、浏览器标题（`ROUTE_SYNC`）和会话过期（`SESSION_EXPIRED`）。

### 数据源安全配置

| 配置 | 说明 |
| --- | --- |
| `bi.datasource.secret-key` / `BI_DATASOURCE_SECRET_KEY` | 加密数据源密码的 AES-256 密钥（Base64，32 字节）。生产必须设置，不要存进数据库；更换密钥后已保存的密码需重新填写 |
| `bi.datasource.blocked-hosts` | 禁止连接的主机名或 IP（默认含云厂商元数据地址）；`block-link-local` 默认拒绝 `169.254.0.0/16` |
| `bi.datasource.allow-embedded` | 是否提供「H2 内存库」类型，只在 dev / e2e 打开 |
| `bi.datasource.max-tables` / `preview-rows` | 单次同步的表数上限（默认 5000）；预览行数（默认 50） |
| `bi.platform.warehouses` | 部署配置的内置数据源，界面只读，可测试与同步 |

数据源仅对数据管理员与平台管理员开放。连接参数仅接受各类型白名单项，强制禁用 MySQL 本地文件读取、自动反序列化与多语句执行；预览仅限已同步的表且按用户密级脱敏，尚未建模的列按列名和注释推断密级；所有操作写入审计日志。

已保存的密码只用于原来的主机、端口和用户名，修改其中任一项都要重新输入密码。连接修改或删除后，各节点从下一次查询起使用新配置，正在运行的查询在原连接上执行完毕（最长保留 10 分钟）。

---

## 工程质量门禁

[P5b / P5c 模型与实体识别](docs/design/model-and-entity-validation.md)说明了模型接入、实体消歧、执行前核对与多模型评测。

[P5 明细、计数与执行前校验](docs/design/detail-and-count.md)说明了单表明细的适用边界和独立盲测结果。

[业务本体 P4 独立盲测](docs/design/business-blind-validation.md)说明了如何冻结题集、复核关联、计算错误执行率和统计管理员维护用时。

| 门禁 | 命令 | 规则 |
| --- | --- | --- |
| 格式 | `cd backend && ./mvnw spotless:apply -pl '!.'` / `npm run format` | google-java-format；Prettier |
| 静态检查 | `cd backend && ./mvnw verify` | Checkstyle（0 违规）、SpotBugs（Max/Medium，0 缺陷）、JSpecify 空安全注解 |
| 单元与快照 | `cd backend && ./mvnw verify` | 黄金 SQL 快照（五种方言，`-Dgolden.update=true` 重新生成）、OpenAPI 契约快照（`-Dcontract.update=true`） |
| 架构约束 | `ArchitectureTest` | 审查隔离、仅查询引擎接触 JDBC/Calcite、语义层在最底层、无循环依赖、控制器不越层 |
| 覆盖率 | JaCoCo / Vitest | 每个模块行覆盖率 ≥ 70%；前端 `src/lib` 行 ≥ 80%、分支 ≥ 70% |
| 集成测试 | `cd backend && ./mvnw verify -Pci` | 额外运行 `@Tag("docker")` 的 Testcontainers 测试（PostgreSQL 元数据库、MySQL / PostgreSQL / SQL Server / ClickHouse 数据源） |
| 禁止新增违规 | `node scripts/no-new-violations.mjs origin/main` | `@SuppressWarnings`、`@Disabled`、`eslint-disable`、`: any`、`@ts-*`、`@skip` 等只减不增 |
| 端到端 | `cd e2e && npm run e2e` | Cucumber + Playwright（`@smoke` + `@core`；选中 0 个场景即失败） |
| 无障碍 | `cd e2e && npm run e2e:accessibility` | axe WCAG 2.1 AA（含几何布局不变量校验），夜间运行 |
| 密钥扫描 | gitleaks（`.gitleaks.toml`） | 仅放行本地 profile 中的一次性签名密钥 |

CI（[.github/workflows/ci.yml](.github/workflows/ci.yml)）按改动路径只运行受影响的通道，最终由 `result` 汇总为单一必需检查；[nightly.yml](.github/workflows/nightly.yml) 定时运行无障碍扫描与依赖审计。

---

## Roadmap（路线图）

- [x] **v1 核心闭环**：统一语义层与 `sq/1` 编译器（H2 / PostgreSQL / StarRocks / Doris）、多轮问数与歧义澄清、归因计划 + DAG + 隔离审查 Agent、自助分析台、交互看板（下钻/联动/导出）、指标双人评审与试算对比、行列权限与脱敏预览、数据新鲜度与按人算权订阅告警、一键本地与 Docker 快速体验
- [x] **第三阶段** 支持向量检索、两层指标关系图谱、Java 时序预测、异常检测、置换检验和 MCP 工具。详见[配置与使用](docs/design/intelligence.md)。
- [x] **第四阶段** 支持外部快照、企业消息、部门授权与审批、手机问数和看板阅读。
- [x] **第二阶段** 已支持自由看板、页签、大屏轮播、分析级聚合及窗口计算、固定粒度计算、交叉表小计及转置、指标分级会签和定时生效。见[操作说明](docs/design/phase-two.md)。
- [ ] **移动端专项适配** 继续完善移动端编辑和触控交互。

「企业 → 数据集 → 表关系 → 自动分析」可识别行粒度、字段业务名称、聚合口径和候选维表，逐项复核后采用到草稿。详见[自动建模与成本验证](docs/design/auto-modeling.md)。

问数出现反复澄清或指标错误时，用户可以在「纠正业务词」中提交短语和目标指标。管理员在「企业 → 口径治理 → 业务概念 → 知识缺口」查看自动候选，采纳后仍须回放和双人审批。见[持续进化与两轮验证](docs/design/continuous-learning.md)。

「企业 → 口径治理 → 业务概念」支持管理员维护概念和正反例，回放新旧效果，由另一位管理员审批，按历史版本创建回滚提案。详见[业务概念治理与两轮验证](docs/design/hint-governance.md)。

支持[向量语义召回与本体校验](docs/design/vector-hints.md)，默认关闭，显式选择规则引擎不会调用远端嵌入。另有[业务词义建议与四组对照评测](docs/design/ontology-evaluation.md)。开发环境默认启用，通用部署默认使用影子模式。租户管理员可在「企业 → 口径治理 → 业务概念 → 召回设置与效果」在线切换、回退模式并查看近 30 天的推荐与采纳。按业务域选择指标，再设置组合主题。可在演示租户新会话试问“上周各渠道退给顾客多少钱”。即使没有命中已配置的完整词组，也可组合业务动作和计量单位，确认退款口径后再取数。反馈驱动的词义提案沿用[本体治理设计](docs/design/ontology-roadmap.md)。

<details>
<summary>查看 v1 已知能力边界与设计文档差异详情</summary>

- 框架升级为 Spring Boot **4.2**（Jackson 3 `tools.jackson.*`、Spring Security 7、Spring AI 2.1）；流式接口采用 Spring MVC `SseEmitter` + 虚拟线程并支持按 `Last-Event-ID` 重放。
- 语义模型当前从 YAML 与元数据库加载，目录支持同义词、向量和关系检索；多轮问数支持可选模型消解指代，合并与澄清由规则引擎校验（不跨对话）。
- 数据源已支持 MySQL、PostgreSQL、StarRocks、Doris（MySQL 协议）、SQL Server、ClickHouse 直连及 Excel / CSV 文件快照，Oracle、Hive、MaxCompute 和 REST API 可在部署时配置为快照；数据集建模支持物理表与自定义只读 SQL 主表、星型关联（主表 + 多对一 / 一对一维表），计算字段仅支持行级计算（最多 3 层引用、每数据集最多 50 个）。
- 看板单板最多 30 个组件、自动排版或 12 列自由布局、自动刷新最短 5 分钟、下钻沿语义层维度层级且限 3 层、分享为站内鉴权链接，版本历史保留最近 30 版且不提供差异对比。
- 邮件写入 `report_outbox`，可启用内置 SMTP 投递或保留外部中继；告警支持最多 5 个条件（阈值、同环比、异常波动）的全部满足或任一满足，不支持嵌套，按单维度拆分；数据权限规则间固定为 OR、条件内为 AND，支持多节点 5 秒内同步。
- 指标管理默认由其他管理员批准，也可配置分级会签及定时生效、原子指标新建与复合指标（由原子指标构成、最多 5 个指标）；自助分析行维度最多 3 个、列维度 1 个、指标 10 个，每人最多保存 100 个分析。

</details>

---

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。欢迎提交 Issue、讨论设计或发起 Pull Request！
