<div align="center">

# agentic-bi（智析 BI）

**基于可演进语义本体的企业级 AI 数据智能体（Agentic BI） · 模型负责理解与决策，引擎负责计算与权限**

[![CI](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml/badge.svg)](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-ai)
[![React](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

**简体中文** · [English](./README_EN.md)

</div>

---

> **An open-source enterprise AI data agent (Agentic BI) built on an evolvable semantic ontology** — models handle intent, planning & attribution; the deterministic engine enforces SQL compilation, metric governance & row/column security.

**agentic-bi（智析 BI）** 是基于可演进语义本体的企业级 AI 数据智能体（Agentic BI），基于 Spring Boot 4.2（Java 21）模块化单体与 React 19 + TypeScript + HeroUI v3 + ECharts 6 构建，将「自然语言问数、对话分流与目录发现、深度异动归因、自助分析与时序预测、交互看板、按人算权订阅告警与经营周报、指标口径治理、业务概念持续进化、自动建模与行列级安全」统一在**可演进语义本体与确定性引擎**之上：

- **绝不让 LLM 裸写 SQL**：大模型只产出受约束的语义查询协议（SemQ，`semq/v1`），由 Apache Calcite 语义编译器统一生成多方言 SQL 并强制注入行级权限、列级脱敏与密级控制。
- **快慢双路径 + 隔离审查**：普通对话与元数据咨询走对话分流，不触发查询；日常取数走多轮对话快路径（上下文追问、计量与业务要求澄清、图谱辅助条件筛选、单表明细与实体消歧、口径溯源）；复杂异常归因走 **「计划生成 → 自动并发执行（支持中途停止、调整维度与独立重跑）→ 隔离审查 Agent（`bi-review`）逐数核验」** 慢路径，审查不通过不直接放行。
- **确定性边界与可控演进**：问数执行前逐项核对指标单位、筛选与排除条件，避免丢弃条件直接出数；业务词义概念、在线召回切换、已验证问句与知识缺口均须回放验证与双人审批后生效。
- **口语问数**：可在限定单表或启用自动选数据集时识别带日期的简称、按笔筛选、分组排名与明细。多种解释并存时先追问，见[口语首问](docs/design/multi-turn-qa.md#口语首问)和[临时计算口径](docs/design/temporary-calculations.md)。
- **组合计算**：可按原字段是否为空统计记录，按明确的共同范围计算子集占比，或把两个合计的差额除以其中一项。分组后可继续按计算结果排序，见[计算与追问边界](docs/design/generalization-query-delivery.md)。
- **陌生业务问数**　问数前核对成员、筛选、分组、名次和单位。修改未生效时保留上一次成功结果，补全条件后再查。已核实的数量和单价可逐行计价或计算加权均价。见[第六轮的计算与验证边界](docs/design/generalization-round-six.md)。
- **[上传文件问数](docs/design/question-files.md)**　在输入框上传 Excel、CSV 或制表符分隔的 TSV、TXT。简单表格可直接提问，点「调整」可改汇总方式。多工作表或字段含义不明确时先确认。对话和研报按每轮实际口径展示字段名与汇总方式。普通汇总默认查整张表，文件仅本人可用，24 小时后过期。
- **[问数请求限流](docs/design/question-limits.md)**　工作台读取、会话历史、事件连接、页面回执、提问和通用操作分别计数。提问被限流时保留草稿，事件连接会按提示自动重连。
- **[按业务选择统计时间](docs/design/question-time.md)**　先尊重明确日期与上文。无日期的经营汇总通常看本月至今，库存看最新可见快照，趋势看完整周期，无法确定共同期间时先澄清。分析和看板可以选择「按业务自动」。
- **文件建模**：表头可用括号、空格或下划线标注常见单位。短代码列可用草稿字段说明补充业务名和单位，详见[字典补充与冲突核验](docs/design/generalization-modeling-delivery.md#字典补充与冲突核验)。
- 问数支持用“来自”指定可识别的筛选值，也能在分组问题中询问数量和费用。排名摘要只说明已展示的分组，小于 0.1% 的非零比率会增加显示精度。
- **问答阅读**：提问靠右，回答靠左。取数结果突出结论，询问指标口径时可在卡片中查看计算方式、单位、数据来源和可用维度。
- **选择数据**：点击卡片右侧的「使用此数据集」限定提问范围，最多选择三份。可在原卡片或输入框中取消。超过五份时可按数据集名或指标名搜索。点击指标可直接询问口径，保留输入框草稿。
- **零门槛本地开箱体验**：内置演示数仓与 6 个角色账号，**不配置任何大模型 API Key 也能完整体验**全部问数、归因、看板与治理闭环。

<p align="center">
  <img src="docs/assets/screenshot-caliber-lineage.jpg" alt="agentic-bi 双栏异动归因计划与隔离审查、口径溯源" width="96%" />
  <br />
  <em>双栏分析计划与隔离审查、口径溯源：左侧展示「为什么上周GMV变化了」的 6 步自动并发归因计划（周环比确认、大区/渠道拆解、逐层定位、同期事件召回与汇总结论），底部停靠输入栏支持 <code>@ 选择数据</code> 与会话级模型切换；右侧「口径溯源」依次呈现 <code>bi-review</code> 隔离审查结果（11 处逐数核对 PASS）、已确权指标口径（<code>GMV v2</code>）、实际取数/对比时间窗与数据新鲜度，以及可切换业务/技术模式的交互式取数字段血缘图</em>
</p>

<p align="center">
  <img src="docs/assets/screenshot-attribution-brief.jpg" alt="agentic-bi 双栏异动归因研报与隔离审查核验" width="96%" />
  <br />
  <em>双栏异动归因研报视图：左侧提供「调整计划」「重新分析」「下载报告」及底部 <code>bi-review</code> 审查通过凭证；右侧「归因研报」以研报卡片结构化呈现核心观测指标（968.25 万）、关键变动幅度（-5.29%）、隔离审查核验统计、逐层定位核心结论、证据拆解清单与同期关联业务事件（运维事故单 <code>INC-2041</code>）</em>
</p>

---

## 为什么是 agentic-bi？

| 维度 | 传统 BI | 普通 Text-to-SQL 工具 | **agentic-bi（智析 BI）** |
| --- | --- | --- | --- |
| **SQL 生成与口径一致** | 人工写表/写 SQL，易重复造轮子 | LLM 直接拼 SQL，口径易漂移、易幻觉 | **LLM 只产语义查询协议（SemQ，`semq/v1`）**，编译器按版本化指标口径生成确定性 SQL |
| **复杂异动归因** | 人工层层下钻，耗时长 | 单轮问答，难以多步拆解与交叉印证 | **计划 → 自动并发 DAG（可停可调）→ 隔离审查 Agent 逐数核验** |
| **行级权限与敏感脱敏** | 分散在报表层或视图层 | 容易被 Prompt 绕过或漏加过滤条件 | **编译期强制下推**，对问数、看板、自助分析、订阅告警、MCP、SQL 网关一致生效 |
| **指标治理与变更影响** | 缺乏评审与影响评估 | 无口径版本与变更管控 | **分级会签 + 定时生效 + 近 8 周试算对比 + 影响范围试编译 + 一键回滚** |
| **知识沉淀与自演化** | 靠文档口口相传 | 对话结束即流失 | 对话别名沉淀、差评修正为已验证问句、脱敏纠正汇入知识缺口，**回放与双人审批后生效** |
| **开箱体验** | 部署与建模成本高 | 需先配外部库与 API Key | **一键脚本 / Docker 零配置体验**，内置演示数仓与 6 套角色账号 |

---

## 1 分钟快速启动（Quick Start）

### 方式一：本地一键启动（推荐）

环境要求：**JDK 21+**、**Node.js 24+**。脚本自动完成首次编译、依赖安装并同时拉起前后端（`Ctrl+C` 一键停止）：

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

### 内置账号、账号管理与 OIDC 单点登录

系统提供正式的账号密码登录入口（`POST /api/v1/auth/login`，BCrypt 加密存储于 `local_account` 表，支持 `POST /api/v1/auth/password` 修改本人密码）。本地 / 演示环境默认初始密码为 **`Admin@123456`**（可通过环境变量 `BI_AUTH_BOOTSTRAP_PASSWORD` 自定义）：

| 账号 | 角色 | 数据范围 / 权限 | 推荐体验场景 |
| --- | --- | --- | --- |
| **`admin`** | 系统管理员 | 全部权限与无行限制（密级 3） | 独立部署默认超级管理员账号 |
| **`sam`** | 数据管理员 | 华东 / 华南 / 华北、供应链域、SQL 查看、建模与口径治理（密级 2） | **默认推荐**：归因分析、多轮问数、指标评审、数据源与星型建模 |
| **`alice`** | 华东分析师 | 行级权限限定 `area = 华东`（密级 1） | 对比行级权限隔离、看板下钻、自助分析 |
| **`bob`** | 华南分析师 | 行级权限限定 `area = 华南`（密级 1） | 与 `alice` 对比同一看板/订阅下看到的区域数据差异 |
| **`ada`** | 平台管理员 | 无行限制，拥有「数据权限」「账号管理」与「大模型管理」（密级 3） | 配置行规则与列脱敏、**以任意用户身份模拟预览数据**、管理账号与租户模型 |
| **`guest`** | 访客 | 只读角色 `viewer`，仅华东公开字段（密级 0） | 体验只读权限与敏感列屏蔽 |

平台管理员可在「企业 → 系统管理 → 账号管理」新增/停用账号、调整角色与密级、重置密码或解除锁定（新账号下发只显示一次的临时密码且首次登录须修改，连续输错密码自动暂时锁定）；企业身份系统可通过 OIDC 接入并在登录页展示单点登录按钮。详见 [账号与登录](docs/design/accounts-and-sign-in.md)。

### 3 分钟体验 4 个高光场景

1. **深度异动归因 + 隔离审查**：用 `sam` 登录，提问 **「为什么上周华东GMV下滑了」** → 观察自动并发执行的 5 步 DAG 定位华东直播渠道下滑、关联运维事故单 `INC-2041`，并通过底部 `bi-review` 隔离审查核验；执行中可点「停止分析」，完成后可「调整计划」或「下载报告」。
2. **找数据 → 多轮问数 → 自助分析 / 看板**：新建任务提问 **「有哪些可用的数据集」** 或 **「近8周GMV趋势」** → 点击推荐追问 **「按大区拆开」** → 点击 **「在分析中打开」** 或 **「添加到看板」**。
3. **对话沉淀业务别名 & 概念治理**：提问 **「华东一区就是华东」** 生成别名沉淀卡片；或在「企业 → 口径治理 → 业务概念」体验正反例回放、双人审批与在线召回切换。
4. **行列级权限模拟预览**：切换账号 `ada`（可点击左下角账户，在「外观」中切换深色主题）→ 进入 **「企业 → 数据权限 → 权限预览」** → 选择 `alice` 与数据集 `交易渠道日汇总`，直观查看行策略、敏感手机号列脱敏/禁止查看与真实取数结果。

### 接入自己的大模型与向量模型（可选）

- **租户级页面配置（推荐，免重启）**：管理员进入「企业 → 系统管理 → 大模型管理」，分别管理**对话模型**（OpenAI / DeepSeek / 通义千问 / Ollama / 自定义兼容 Chat Completions 接口，支持测试连接、问数/归因默认与备用降级策略及调用统计）和**向量模型（Embedding）**（自动识别向量维度，密钥经 `SecretCipher` 加密存储）。问数输入框底部可按会话随时切换模型或显式使用本地规则引擎，回答上方标注实际解析方式。详见 [大模型管理与切换](docs/design/model-management.md)。
- **部署级全局模型（可选）**：启动前设置环境变量（密钥由服务端注入，内网免鉴权服务可留空），失败或语义校验不通过时自动回退规则引擎：

```bash
export BI_PLATFORM_LLM_ENABLED=true
export BI_LLM_BASE_URL=http://127.0.0.1:8000/v1
export BI_LLM_MODEL=your-model
export BI_LLM_API_KEY=your-api-key
export BI_LLM_TIMEOUT_SECONDS=25
```

---

## 核心界面预览

新增、编辑和查看详情共用弹窗布局。长表单可以在正文内滚动，标题和保存按钮保持可见。未提交时可按 Esc 关闭。

输入框和下拉框使用统一的焦点提示。用 Tab 移动焦点，方向键切换单选项，空格键勾选或取消复选项。系统启用强制配色时，选择控件跟随系统显示。

[指标目录](docs/design/metric-management.md#41-指标目录)默认分栏查阅，可用上下键逐项查看口径，也可切换紧凑表格批量浏览。两种视图保留当前筛选和所选指标。

[数据集](docs/design/dataset-modeling.md#41-数据集列表)也提供这两种视图。选择数据源即可缩小范围，点选数据集可查看表关系、字段、指标和更新情况。「仅看异常」集中显示发布失败、数据延迟或质量检查未通过的数据集。

[数据源](docs/design/source-catalog.md)默认分栏查阅，可切换为紧凑表格。按接入类型、状态、引用情况和异常类型筛选，查看已同步表、字段和引用数据集。连接、元数据同步和外部快照刷新分别显示结果。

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

架构规则由 `ArchitectureTest`（ArchUnit）在每次 CI 构建中强约束：**隔离审查模块 `backend/bi-review` 编译期仅依赖 `bi-core`（且仅访问 `io.staffos.common..`）**、**仅 `backend/bi-engine` 接触 JDBC / Apache Calcite**、**语义层处于最底层且全局无循环依赖**。

### 模块一览

Java 后端收拢在 `backend/` 目录下，划分为 6 个高内聚 Maven 模块（元数据库使用 Flyway `V1`–`V29` 渐进迁移）：

| 模块 | 内部包 | 职责 |
| --- | --- | --- |
| `backend/bi-core` | `io.staffos.common`, `io.staffos.semantic` | 核心底座与语义层：Scope（租户、角色、行属性、密级）、错误码、ID、脱敏工具；语义模型（域、数据集、指标、口径版本、维度、事件、已验证查询）、YAML 加载、口径治理与影响分析、关系图 |
| `backend/bi-engine` | `io.staffos.query`, `io.staffos.datasource` | 查询引擎与数据源：语义查询协议（SemQ，`semq/v1`）编译（跨数据集、同环比、半可加、派生/复合指标、明细行 `rollup=detail`）、权限注入、多方言（H2 / PostgreSQL / MySQL / StarRocks / Doris / SQL Server / ClickHouse / Oracle）、结果缓存、Calcite SQL 网关、演示数仓；数据源白名单校验、AES-256-GCM 凭据加密、只读连接池、元数据同步与表预览 |
| `backend/bi-review` | `io.staffos.review` | 隔离审查 Agent：逐数核对研报中的数值与证据（0.5% 容差），并重算归因的合计、贡献度、显著性和逐层定位，编译期隔离引擎与 Agent 实现，仅依赖 `bi-core` |
| `backend/bi-agent` | `io.staffos.agent`, `io.staffos.skill`, `io.staffos.evolution` | 智能分析与知识演化：对话分流与目录发现、问句解析（规则 + 可选 LLM + 单表实体消歧）、图谱辅助问数、业务词义与组合召回、多轮追问与澄清、归因计划与虚拟线程 DAG 执行、图表建议、四层技能库（`SKILL.md`）与口径沉淀 |
| `backend/bi-domain` | `io.staffos.modeling`, `io.staffos.metrics`, `io.staffos.analysis`, `io.staffos.dashboard`, `io.staffos.monitor`, `io.staffos.permission`, `io.staffos.freshness`, `io.staffos.graph`, `io.staffos.scheduler` | BI 核心业务域：数据集建模（自动建模、星型关联、计算/分组字段、SQL 视图）、指标分级会签与定时生效、自助分析（11 种计算函数、交叉表小计/转置、Java 内置时序预测与异常检测）、交互看板（自由画布/页签/轮播/版本历史）、订阅告警与经营周报、行列权限与部门树、新鲜度与影响分析 |
| `backend/bi-app` | `io.staffos.app`, `io.staffos.governance` | 启动装配与平台治理：Spring Boot 入口、JWT / 本地账号管理 / OIDC / StaffOS BFF 认证、审计切面、限流与配额、Flyway（V1–V29）、JDBC 存储、REST API、可重放 SSE、MCP Streamable HTTP、ShedLock 定时任务 |
| `frontend` | — | React 19 + TypeScript + HeroUI v3 + Tailwind CSS v4 + Lucide Icons + ECharts 6 前端（浅色石墨极简 / 深海曜石 / StaffOS `blue-nssa` 三主题，支持移动端阅读） |
| `e2e` | — | Cucumber + Playwright 端到端回归与 axe WCAG 2.1 AA 无障碍 + 几何布局不变量扫描 |
| `docs/api` | — | 已评审的 OpenAPI 3.1 契约快照 |
| `docs/regression` | — | 按领域划分的开发约束与回归清单，入口为 [AGENTS.md](AGENTS.md) |

---

## 核心功能详解

<details>
<summary><strong>1. 对话式问数工作台、对话分流与连续归因</strong>（见 <a href="docs/design/conversation-workspace.md">conversation-workspace.md</a>、<a href="docs/design/dialogue-routing.md">dialogue-routing.md</a>、<a href="docs/design/multi-turn-qa.md">multi-turn-qa.md</a>、<a href="docs/design/single-table-qa.md">single-table-qa.md</a>、<a href="docs/design/graph-assist.md">graph-assist.md</a>）</summary>

- **双栏研报工作台**：左侧安静对话流 + 零遮挡停靠式输入栏（支持 `@` 限定最多 3 份有可用指标的数据集、按会话切换问数模型）；右侧可收起研报画布（`归因研报` / `明细数据` / `口径溯源`），集成三层渐进式 `CaliberLineageView`（指标口径与权限时间边界 → [交互式字段血缘图与明细表](docs/design/field-lineage.md) → 分步链路与折叠编译 SQL）。移动端（`≤ 760px` / `≤ 1120px`）自动适配抽屉导航与对话/研报切换。
- **会话续接**：重新打开会话会恢复最近一次提问所选的模型。旧连接断开不影响当前回答，详见[会话事件与上下文](docs/design/dialogue-routing.md#会话事件与上下文)。
- **对话分流与图谱辅助问数**：寒暄、帮助、数据发现与口径咨询直接返回对话与目录卡片，点击指标可查看口径并保留输入框草稿，不执行查询；混合请求单轮完成并只结束一次。未说清指标时，[图谱辅助问数](docs/design/graph-assist.md)（`BI_GRAPH_ASSIST=ACTIVE`，无需 Neo4j）只推荐能同时满足已知渠道、大区、品类等条件的指标并说明理由。
- **多轮追问、计量校验与单表问数**：自动继承上文并标明变更，支持具体日期、排除、数值条件、占比、日均、变化幅度、均值对比、前 N% 与按季度汇总。单位冲突或未识别业务词时先澄清。问数、归因和看板会先核对可用的指标改问。多处重名时[保留本题已确认的选择](docs/design/generalization-round-six.md)，只询问剩余歧义。单数据集支持明细读取（`rollup=detail`）、实体简称消歧与执行前逐项核对。
- **连续归因与工作台动作**：问题明确时自动并发执行归因 DAG，支持中途「停止分析」、结束后「调整计划」（增删最多 5 个拆解维度）或「重新分析」（独立新轮次，保留原结果）；支持单指标回答一键「设为告警」（显式列出无法带入的条件）、按下载人权限导出 Markdown 归因报告、侧栏会话搜索（点击清空或按 Esc 恢复列表，保留当前会话）与常用问题收藏（每人 50 条）。[图谱辅助归因](docs/design/graph-attribution.md)（`BI_GRAPH_ATTRIBUTION=ACTIVE` 启用，默认影子统计）会补拆同期事件涉及的维度，并检查比率与复合指标由哪一项带动。
- **陌生业务库** 接入后采用自动建模建议即可提问。系统从列注释识别单位和状态含义，按提问人的权限查找客户、地区和产品名称，并支持指标比例、连续变化、「或」条件和明细追问。含义不清时先追问。做法、首次盲测成绩与局限见[陌生业务库问数](docs/design/unfamiliar-business.md)。

</details>

<details>
<summary><strong>2. 自助分析台与内置时序智能</strong>（见 <a href="docs/design/self-service-analysis.md">self-service-analysis.md</a>、<a href="docs/design/intelligence.md">intelligence.md</a>）</summary>

- **可视化探索**：从字段面板选指标（≤10）、行维度（≤3）、列/图例（1）、时间粒度与同环比、筛选（≤20）、汇总条件（≤5）、排序与前 N，不兼容维度自动灰显说明；支持 8 种图表自动推荐与切换、点击「只看/排除/下钻」、20 步撤销、保存与租户共享、导出 Excel / CSV 与一键「添加到看板」。
- **分析级计算字段与交叉表**：支持最多 10 个计算字段（`sum/avg/min/max/count`、累计求和、移动平均、上一行、排名、组内占比与固定粒度 LOD）；交叉表支持按原口径重算层级小计与行列转置，计算字段与交叉表可带入看板，按查看人权限实时重算，并按页面行列导出。
- **Java 内置时序预测与异常检测**：无需独立 Python 计算服务，选中指标即可直接运行 8–180 期回测与 1–12 期预测（含误差区间）、MAD 异常点识别与前后两段均值置换检验。

</details>

<details>
<summary><strong>3. 交互式看板与版本历史</strong>（见 <a href="docs/design/dashboards.md">dashboards.md</a>）</summary>

- 支持从问数/分析一键加入或自然语言生成组件（单板 ≤30 组件），支持 12 列流式栅格与**自由布局**（鼠标拖动与键盘移动/缩放）、**多页签**与全屏**大屏轮播**（10 / 30 / 60 秒）。
- 支持时间/维度全局筛选、跨组件点击联动、按维度层级或任意其他维度下钻（最多 5 层）、带筛选跳转到另一个看板、定时自动刷新（5 / 15 / 30 / 60 分钟）、看板级数据新鲜度汇总、整板导出 Excel / 打印 PDF、带筛选状态的站内链接分享，以及移动端横向组件目录跳转。
- **版本历史**：每次发布保留历史版本（最多 30 版，含计算字段），创建人与管理员可按当前权限实时预览旧版并恢复到草稿，重新发布后生效。

</details>

<details>
<summary><strong>4. 指标治理、业务概念治理、持续进化与影响分析</strong>（见 <a href="docs/design/metric-management.md">metric-management.md</a>、<a href="docs/design/hint-governance.md">hint-governance.md</a>、<a href="docs/design/continuous-learning.md">continuous-learning.md</a>、<a href="docs/design/impact.md">impact.md</a>）</summary>

- **指标全生命周期治理**：支持新建原子与复合指标、双版本结构与近 8 周试算对比、**1–5 级顺序会签**（提交人不得自批）与**定时生效**（`BI_METRIC_TICK`）、负责人转交与上下线、一键回滚、语义检索（本地/向量模型/pgvector）与两层关系图谱（本地/Neo4j），目录底部提供 **MCP Streamable HTTP**（`/api/v1/mcp`）接入。
- **企业 → 数据血缘**：按名称、标识或类型查找资产，追踪物理表列、数据集、指标、图表和订阅之间的依赖。支持已保存草稿的只读发布模拟，数据源结构变更、质量异常和延迟待发任务可就地查看影响。
- **血缘和影响分析**：数据集字段、指标详情、发布检查和口径评审共用依赖图。问数与自助分析的口径溯源也可逐节点查看本次查询的上下游。详见[入口与范围](docs/design/impact.md)。
- **数据集影响分析**：在数据集详情点击依赖关系图节点，追踪字段、指标、图表和看板的上下游关系。可查看下游引用分布，按资产类型筛选并展开引用路径。已发布的可编辑数据集可切换到「草稿变更」，核对已保存修改的影响。
- **发布前影响分析**：数据集发布检查与指标口径评审集成「影响范围」，按资产分组展开引用路径，支持当前权限下的只读试编译（默认本地关系，支持按租户接入 Neo4j）。
- **口径治理工作台**：在「企业 → 口径治理」集中处理指标变更、概念提案和对话沉淀。点选待办可对照新旧口径、试算与影响范围；从「沉淀记录」查看已处理卡片并按权限回滚。问数反馈、已验证问句、自动化准入、节假日安排均有独立入口。
- **业务概念治理与持续进化**：管理员在「企业 → 口径治理 → 业务概念」维护租户业务概念（正反例同步回放、双人审批、版本历史与回滚提案）、在「召回设置与效果」在线切换/回退租户词义模式并查看近 30 天推荐与采纳、将差评修正为租户隔离的已验证问句，并在「知识缺口」审阅经用户显式脱敏授权提交的业务词纠正候选；另见 [ontology-evaluation.md](docs/design/ontology-evaluation.md)、[vector-hints.md](docs/design/vector-hints.md)。

</details>

<details>
<summary><strong>5. 数据源直连、自动建模、计算/分组字段与外部快照</strong>（见 <a href="docs/design/direct-sources.md">direct-sources.md</a>、<a href="docs/design/dataset-modeling.md">dataset-modeling.md</a>、<a href="docs/design/calculated-fields.md">calculated-fields.md</a>、<a href="docs/design/auto-modeling.md">auto-modeling.md</a>、<a href="docs/design/phase-four.md">phase-four.md</a>）</summary>

- **操作确认**：放弃修改、恢复版本、回滚口径或删除已保存的内容前，可在弹窗中核对对象和影响，按 Esc 取消。恢复看板只更新草稿，回滚指标口径立即生效。数据源仍被使用时，点「查看引用」可直接查看相关数据集。
- **多源直连与文件/快照**：界面直连 MySQL、PostgreSQL、StarRocks、Doris、**SQL Server（2016+）、ClickHouse（23.8+）与 Oracle（12.2+，驱动由部署方安装）**（实时查询，无快照行数上限）；支持 CSV（UTF-8 / GBK）与多工作表 Excel 上传、追加/覆盖更新、历史版本恢复与目录定时刷新；Oracle、Hive、MaxCompute 与 REST API 支持部署配置外部快照与定时刷新（失败保留原数据并通知管理员）。
- **语义建模与自动建模**：支持物理主表（Schema / 分层折叠树 + 字段速览）与自定义只读 SQL 主表（Calcite 校验与 20 行抽样）；支持星型 N:1 / 1:1 关联与键唯一性/匹配率检查；「自动分析」识别行粒度、字段业务名、聚合口径与候选维表，复核后采用到草稿并可撤销。
- **行级计算字段与分组字段**：支持 22 个跨方言白名单函数与方括号引用、5 行实时试算，以及离散归组/数值分档预览（敏感级别自动继承）。

</details>

<details>
<summary><strong>6. 订阅告警、经营周报、行列权限与数据新鲜度</strong>（见 <a href="docs/design/subscriptions-alerts.md">subscriptions-alerts.md</a>、<a href="docs/design/report-operations.md">report-operations.md</a>、<a href="docs/design/data-permissions.md">data-permissions.md</a>、<a href="docs/design/data-freshness.md">data-freshness.md</a>）</summary>

- **按人算权订阅与组合告警**：看板订阅与指标告警一律按收件人权限分别计算；告警支持最多 5 个条件（阈值、同环比、基于 `SeriesAnalytics` 的异常波动）的「全部满足 / 任一满足」、试运行、数据未就绪等待及「分析原因」直达归因，触发后可自动附上审查通过的分析结论；异常从开始到恢复全程可跟踪处理；支持消息中心、邮件、企业微信、钉钉、飞书与 Webhook。
- **问数诊断**：在回答旁点「查看处理过程」核对耗时、缓存和页面交付，支持复制诊断编号。管理员可在「企业 → 运行诊断」按编号查看本租户的脱敏摘要，核对[运行趋势、问数复核、模型估价、数据健康与任务投递](docs/design/observability-p1.md)。[持续运营](docs/design/observability-p2.md)支持受控追踪、租户预算、跨实例查询排队和发布对照。Prometheus 默认禁止读取，接入方法见[采集与探针](deploy/observability/README.md)。
- **消息中心**：从侧栏底部的铃铛进入，按类型筛选消息，可勾选「只看未读」，直接查看订阅指标、告警条件和故障原因，按需展开表格和补充说明。
- **经营报告**：支持定时生成日报、周报和月报（摘要或维度拆解），数据未更新时最多等 4 小时，默认按每位收件人自己的数据权限分别生成，经隔离审查通过后多渠道投递（企业消息仅发摘要与需登录查看的站内全文链接），未通过审查自动进入管理员「人工复核」队列。
- **行列级权限与部门树**：支持部门层级树继承、批量添加成员、用户入组申请审批、同数据集行规则复用、列级 3 种脱敏模式与管理员身份模拟预览（多节点 5 秒同步）。
- **数据源详情**：默认展示表目录和首张表的字段。在「跨表搜索」按名称、注释和类型查找字段，点击「定位字段」返回所属表。「概览」提供连接检查、数据表和最近操作。只有主动预览才读取样例行。详见[数据源详情](docs/design/dataset-modeling.md#数据源详情)。
- **数据新鲜度与数据源巡检**：支持 `T+N HH:MM` 时效声明、定时探测、ETL 回调 `POST /api/v1/freshness/datasets/{key}/updated` 失效缓存与唤醒等待中的订阅；数据源支持后台同步与按小时/天/周定时同步、自动检查表结构变更影响，并定期检查连接健康在持续失败时通知管理员。

</details>

---

## 生产部署与安全配置

### StaffOS Platform 集成与容器化部署

仓库提供面向 StaffOS Platform 的同源部署编排与声明式产品清单，位于 [deploy/](deploy/)：

前后端由 [GitHub Actions](.github/workflows/publish-images.yml) 自动构建并推送至 `ghcr.io/staff-os/agentic-bi-api` 和 `ghcr.io/staff-os/agentic-bi-web`（Linux amd64），只发布已在 `main` 上通过 CI 的提交。在 `deploy/.env` 中设置统一的 `BI_IMAGE_TAG`（生产建议固定已发布 `v*` 标签或 `sha-完整提交号`），详情见 [GHCR 镜像发布与部署](docs/design/container-publishing.md)：

```bash
docker compose --env-file deploy/.env -f deploy/docker-compose.yml pull bi-api bi-web
docker compose --env-file deploy/.env -f deploy/docker-compose.yml up -d
```

- [deploy/docker-compose.yml](deploy/docker-compose.yml)：独立元数据库（`pgvector/pgvector:1.0.0-pg16`）、后端 `bi-api` 与前端 `bi-web`（`web-platform` 镜像），加入外部网络 `platform_net`，只读挂载 `deploy/integrations`（外部快照驱动与 `enterprise.yml`）。部署前请复制 [deploy/.env.example](deploy/.env.example) 为 `deploy/.env` 并替换所有密钥占位符；启用向量索引前见 [数据库初始化与升级](docs/design/intelligence.md#pgvector-和-neo4j)。
- [deploy/staffos/product-manifest.yaml](deploy/staffos/product-manifest.yaml)（同步由 `GET /.well-known/staffos-manifest.yaml` 提供）：声明产品标识 `bi`、前端 `/apps/bi`、后端 `/api/bi`（`stripPrefix: 2`）与 4 套角色模板（`bi:viewer`、`bi:analyst`、`bi:steward`、`bi:admin`）。

| 关键配置 | 说明 |
| --- | --- |
| `BI_SECURITY_STAFFOS_ENABLED` / `GATEWAY_URL` / `PRODUCT_KEY` / `CACHE_TTL` | 启用 StaffOS 网关 BFF 会话认证（默认 `false`），校验 `STAFFOS_SID` 并回查网关 `/auth/me`（默认缓存 `15s`） |
| `BI_PLATFORM_DEMO_ENABLED` | 是否加载内置演示数仓与语义模型（默认 `false`） |
| `BI_DATASOURCE_SECRET_KEY` | AES-256-GCM 密钥（Base64，32 字节），统一加密数据源密码、对话模型与向量模型密钥，生产必须设置 |
| `BI_SMTP_HOST` / `BI_SMTP_FROM` | 启用内置 SMTP 发信（默认仅写入 `report_outbox`；启用前检查历史待发记录并停用外部中继） |
| `BI_PGVECTOR_ENABLED` / `BI_NEO4J_URL` / `BI_GRAPH_MODE` / `BI_GRAPH_ASSIST` / `BI_GRAPH_ATTRIBUTION` / `BI_MCP_ORIGINS` | 可选 pgvector 向量检索、Neo4j 关系图/影响分析、图谱辅助问数与归因、MCP CORS 白名单 |
| `BI_HINTS_MODE` | 业务词义建议部署级默认开关：`OFF` / `SHADOW`（通用默认）/ `ACTIVE`（开发环境默认，租户可在线覆盖） |
| `BI_DATASET_CHOICE` | 几份数据有同名指标、问题又没有指定时，是否由系统选择：`OFF` / `SHADOW`（默认，只统计）/ `ACTIVE`。租户管理员可在「口径治理」的「自动化准入」中核对条件并单独切换，见[自动选数据集](docs/design/unfamiliar-business.md#自动选数据集) |
| `BI_REVIEW_STRUCTURE` | 审查是否核对归因逻辑（合计、贡献度、显著性、逐层定位和主要原因）：`OFF` / `SHADOW`（默认，只统计）/ `ACTIVE`。告警的自动分析始终核对，见[归因逻辑核对](docs/design/agent-and-review.md#53-归因逻辑核对) |
| `BI_REPORT_MAIL_DOMAINS` | 周报可以发往的站外邮箱域名，逗号分隔。只用于按创建者权限生成的周报，且须由管理员批准。不设置则只能发给有账号的用户 |
| `BI_PLATFORM_SHARED_EDITOR` | 多租户共用部署时，唯一可以修改共用指标的租户。不设置则任一租户的数据管理员都能改，改动影响所有租户，见[租户归属](docs/design/tenant-ownership.md) |

数据源仅对数据管理员与平台管理员开放：连接参数按类型白名单校验，强制禁用 MySQL 本地文件读取、自动反序列化与多语句执行，默认拦截链路本地地址（`169.254.0.0/16`）与云元数据主机；预览按密级脱敏（未建模列按列名与注释推断密级）；已保存密码绑定原主机/端口/用户名，修改任一项须重填密码，连接变更后多节点从下一次查询生效（运行中查询最长保留 10 分钟）；所有操作写入审计日志。

---

## 设计文档索引（`docs/design/`）

完整文档导航与推荐阅读顺序见 **[设计文档总索引](docs/design/README.md)**。

从业务表到答案的完整流程见[智析 BI 如何把业务问题算对](docs/design/nlq-accuracy.md)。文中用门店实收示例解释自动建模、业务本体、问数校验与评测边界。早期方案和历史复测见[问数技术设计与演进方案](docs/design/nlq-architecture-and-generalization.md)。

[准确性三项核验](docs/design/nlq-accuracy-p0.md)补充独立数字对照、逐项原句核对与自动关联复验。原句检查默认只观察。自动关联无法在有限范围内核实全部主表行时，需要具备完整权限的租户管理员在发布弹窗发起全量核验。数据变化后可在「表关系」复验正式版。

[P0 实施与复验](docs/design/nlq-p0-delivery.md)说明完整身份键如何从建模进入业务对象建议、共享维度如何隔离画像，以及如何观察和启用问数执行前的原句核对。

[整库建模 P1](docs/design/database-modeling-p1.md)位于「企业 → 数据集 → 更多数据集操作 → 整库建模」。先在同一来源内分析已同步表，按业务粒度拆分，再由管理员一次确认多份独立草稿。默认不读业务行，支持有限验键、任务恢复和失败项重试。

[对话中的对象问数](docs/design/unified-business-questions.md)支持在普通输入框询问按发生时或按指定日期归属的问题。管理员先发布并验证历史关系，在「问数试点设置」启用历史归属并将「对话中的对象问数」切到生效。按提示选归属，核对日期后点击「确认取数」。默认关闭，观察模式保留原回复。生效后从「更多 → 高级查询」进入手选表单。

[问数 P2](docs/design/nlq-p2-delivery.md)由租户管理员在「企业 → 数据集 → 业务对象 → 发布包与效果跟踪 → 问数试点设置」分别启用。普通问数支持按已发布名称、别名解释多语言问题。「问数 → 对象问数」支持先核对条件，再按共同属性、发生时或指定观察日对齐同一来源的多份数据集。新能力默认关闭。

[问数 P3](docs/design/nlq-p3-delivery.md)将整库推断的业务别名、共同实体和组合条件接入普通问数。管理员在整库建模候选中查看、搜索词义及其依据，发布时核对共享维度。组合条件沿用「多语言召回」试点，区分逐条筛选与分组汇总后筛选。不会自动发布或覆盖已发布的词义。

[问数语言包](docs/design/language-packs.md)统一管理建模、路由、时间、条件和对象问数使用的词义。为已有语法增加语言时，在 [bi-core 语言目录](backend/bi-core/src/main/resources/io/staffos/language)登记语言并提供相应的字面词组。文档包含最小示例与回归步骤。

[问数与自动建模规则审查](docs/design/nlq-audit.md)说明字段角色、业务用语、计量单位和成员排除的证据要求，列出缺少依据时应当澄清的场景及回归入口。

[整库建模语义推断](docs/design/semantic-inference.md)通过 `BI_MODELING_INFERENCE=OFF|SHADOW|ACTIVE` 控制，默认关闭。启用时调用租户已配置的问数模型，生成并反查候选别名。共同实体由来源、键对、角色及权限证据决定。发布前核对口径，观察模式也会调用模型。

[多语言问数设计](docs/design/multilingual-nlu-ir.md)的[阶段 0 与阶段 1](docs/design/multilingual-nlu-baseline.md)提供逐题回归对照和离线语义检查。[阶段 2](docs/design/multilingual-intent.md)增加可本地训练的中英意图分类器，默认关闭。首版仍处于工程验证期，不依据分类分数执行查询。

[阶段 2.1 独立实验](docs/design/multilingual-intent-21.md)比较原分类器和 E5、XLM-RoBERTa 的微调结果。候选模型仅用于离线评估，复现见[实验脚本](scripts/nlu/experiments/README.md)。

[阶段 2.2 E5 实验](docs/design/multilingual-intent-22.md)评估中英文混合表达、歧义和高置信度误判。新模型尚未达到全部语言的上线目标，现有分流不变。详见[复现说明](scripts/nlu/e5/README.md)。

[魔搭模型与跨行业问数实验](docs/design/multilingual-modelscope.md)对照了微调 E5-base、Qwen3-Embedding 和外部训练问句的效果。候选仅供离线验证，[实验步骤与来源清单](scripts/nlu/modelscope/README.md)可用于复现。

[E5-base 后续优化](docs/design/e5-base-transfer.md)在六个保留行业及四批历史问法上核对泛化、回退与误判。候选仍有历史分组未达标，未切换应用模型。详见[训练和复验步骤](scripts/nlu/transfer/README.md)。

[E5-base 知识蒸馏](docs/design/e5-base-distillation.md)对照两批新行业和五批历史问句。12 层单模型加复核的单条推理约快 3 倍，首批中文和历史高分误判仍需改善。保留为[离线候选](scripts/nlu/distill/README.md)。

| 领域 | 文档 |
| --- | --- |
| **总体架构与核心原理** | [总体架构设计](docs/design/architecture.md) · [语义查询引擎实现原理（SemQ / bi-engine）](docs/design/semantic-query-engine.md) · [快慢双路径 Agent 与独立审查（bi-agent & bi-review）](docs/design/agent-and-review.md) |
| **问数与智能分析** | [对话式问数工作台](docs/design/conversation-workspace.md) · [问数对话分流](docs/design/dialogue-routing.md) · [多轮问数](docs/design/multi-turn-qa.md) · [单表问数与实体消歧](docs/design/single-table-qa.md) · [陌生业务库问数](docs/design/unfamiliar-business.md) · [图谱辅助问数](docs/design/graph-assist.md) · [图谱辅助归因](docs/design/graph-attribution.md) · [大模型管理与切换](docs/design/model-management.md) |
| **分析与看板** | [自助分析](docs/design/self-service-analysis.md) · [交互式看板](docs/design/dashboards.md) · [智能检索、时序预测与 MCP](docs/design/intelligence.md) |
| **数据源、建模与血缘** | [直连数据源（SQL Server / ClickHouse / Oracle）](docs/design/direct-sources.md) · [SQL 方言与 JDBC 适配](docs/design/dialect-refactoring.md) · [数据集建模](docs/design/dataset-modeling.md) · [计算字段与 SQL 数据集](docs/design/calculated-fields.md) · [自动建模](docs/design/auto-modeling.md) · [指标管理与分级会签](docs/design/metric-management.md) · [字段血缘图](docs/design/field-lineage.md) · [血缘和影响分析](docs/design/impact.md) |
| **本体演进与持续进化** | [本体增强（按需召回 / 五层诊断 / SQL 规则 / 值域画像 / Diff 飞轮 / 口径时间线）](docs/design/ontology-enrichment.md) · [业务词义评测](docs/design/ontology-evaluation.md) · [向量与本体联合验证](docs/design/vector-hints.md) · [业务概念治理与在线召回](docs/design/hint-governance.md) · [持续进化](docs/design/continuous-learning.md) |
| **评测与路线规划** | [统一问数评测集（428 题）](docs/design/question-evaluation.md) · [企业真实业务盲测](docs/design/business-blind-validation.md) · [产品路线图（W7–W11）](docs/design/product-roadmap.md) · [历史计划（W0–W6）](docs/design/development-plan.md) |
| **企业运维与安全** | [问数运行诊断与采集](docs/design/observability-p0.md) · [租户归属](docs/design/tenant-ownership.md) · [账号管理与 OIDC 登录](docs/design/accounts-and-sign-in.md) · [订阅与告警](docs/design/subscriptions-alerts.md) · [文件建模、经营周报与多实例](docs/design/report-operations.md) · [数据权限](docs/design/data-permissions.md) · [数据新鲜度与数据质量](docs/design/data-freshness.md) · [企业集成与移动端（第四阶段）](docs/design/phase-four.md) · [GHCR 镜像发布与部署](docs/design/container-publishing.md) |
| **前端设计系统** | [UI 设计系统与工程防线](docs/design/ui-design-system.md) · [根目录 DESIGN.md](DESIGN.md) |

---

## 工程质量门禁

测试发布会保存实例和业务验收证据，已配置测试机时 [交付回执](docs/design/codex-delivery.md) 会核对实际版本及前后端镜像。定时任务可对同一验收版本执行[旧题回归和独立数字校验](docs/design/business-blind-validation.md#同一版本上的普通回归与严格校验)。[工程回归规则](docs/regression/engineering.md#跨领域红线与检查)列出每条红线的检查和人工复核范围。

测试环境支持版本核验、权限与业务冒烟检查、失败后恢复。自动 PR 交付会保存包含检查、交付文件和镜像摘要的回执。重点问数可用已封存的独立数字金标做逐轮验收。见[测试发布](docs/design/container-publishing.md#测试环境部署与回滚)、[交付回执](docs/design/codex-delivery.md#自动交付命令)和[业务盲测](docs/design/business-blind-validation.md)。

分支交付使用[统一 PR 预检](docs/design/pre-pr.md)。每个克隆首次运行 `node scripts/pre-pr.mjs --install-shared 测试机SSH别名`，对所有工作树生效。推送时按累计改动自动做快速检查，创建 PR 使用 `node scripts/pre-pr.mjs --create "标题" 正文文件路径`。单元、数据库和浏览器测试由 CI 执行，必需检查和审查通过后才能合并。改动预检、CI、测试编排或数据库容器测试时，先在测试机执行完整预检。

使用 [`$bi-unattended`](docs/design/bi-unattended.md) 按需执行本地队列、独立复核和巡检。队列只准备候选，不写远端。

在 Codex 中用 [`$bi-agent-eval`](docs/design/bi-agent-eval.md) 对比诊断规则和独立答卷，复查历史退化。用 `node e2e/agent-eval/cli.mjs replay e2e/agent-eval/regression . ../eval-run` 执行离线回放。

在 Codex 中用 [`$bi-triage`](docs/design/bi-triage.md) 受理用户反馈，核对部署与主线、执行分组回归并区分待修、待发布和符合预期。

在 Codex 中用 [`$bi-verify`](docs/design/bi-verify.md) 验收智析 BI。输入 `node e2e/verify/map.mjs "已选还问"` 可从反馈查找入口、角色、反例和浏览器场景。历史缺陷支持对照修复前后，真实 StaffOS 登录单独记录。

在 Codex 中使用 [`$bi-delivery`](docs/design/codex-delivery.md) 按目标并行开发、自测并跟进 PR。主线分别核对工程检查 `result` 和当前提交的审查状态 `bi-codex-review`。修复后在原 PR 复审。

后端本地完整检查推荐在仓库根目录执行 `node backend/verify.mjs`，Windows 和 Linux 使用同一命令。追加 `--clean` 从头构建，追加 `--ci` 运行 Docker 测试。脚本使用仓库的 Maven Wrapper，打包后并行执行应用测试、其他模块测试和静态分析。[并行检查说明](docs/design/backend-verification.md)列出了对应门禁和排错方法。

标准 Maven 入口仍然可用。在 `backend/` 执行 `./mvnw -B -ntp verify`，Windows 使用 `.\mvnw.cmd -B -ntp verify`。资源紧张时可追加 `-T1 -Dbi.eval.workers=1`。CI 使用标准 `verify -Pci` 独立校验完整生命周期。

| 门禁 | 命令 | 规则 |
| --- | --- | --- |
| 格式 | `cd backend && ./mvnw spotless:apply -pl '!.'` / `cd frontend && npm run format` | google-java-format（AOSP 4 空格，绑定 `compile` 阶段）；Prettier；根目录 `.editorconfig` |
| 静态检查 | `cd backend && ./mvnw verify` | Checkstyle（0 违规）、SpotBugs（Max/Medium，0 缺陷）、JSpecify 空安全注解 |
| 单元与快照 | `cd backend && ./mvnw verify` | 黄金 SQL 快照（七种方言，`-Dgolden.update=true`）、OpenAPI 契约快照（`-Dcontract.update=true`） |
| 架构约束 | `ArchitectureTest` | 审查隔离、仅查询引擎接触 JDBC/Calcite、语义层在最底层、无循环依赖、控制器不越层 |
| 覆盖率 | JaCoCo / Vitest | 每个后端模块行覆盖率 ≥ 70%；前端 `src/lib` 行 ≥ 80%、函数 ≥ 80%、分支 ≥ 70% |
| 集成测试 | `cd backend && ./mvnw verify -Pci` | 额外运行 `@Tag("docker")` 的 Testcontainers 测试（PostgreSQL 元数据库、MySQL / PostgreSQL / SQL Server / ClickHouse 数据源） |
| PR 规模 | `node scripts/pr-size.mjs origin/main` | 新增产品代码不超过 1000 行，超过须拆分或写明 `Large-Change: 原因` |
| 提交前 Java 检查 | `node scripts/java-check.mjs` | 只对改动的后端模块运行 SpotBugs |
| 禁止新增违规 | `node scripts/no-new-violations.mjs origin/main` | `@SuppressWarnings`、`@Disabled`、`eslint-disable`、`: any`、`@ts-*`、`@skip`，以及手工构造查询对象等只减不增 |
| 端到端 | `cd e2e && npm run e2e` | Cucumber + Playwright（`@smoke` + `@core`；选中 0 个场景即失败） |
| 无障碍 | `cd e2e && npm run e2e:accessibility` | axe WCAG 2.1 AA（含 8 项运行时几何布局不变量校验），夜间运行 |
| 密钥扫描 | gitleaks（`.gitleaks.toml`） | 仅放行本地 profile 中的一次性签名密钥 |

CI（[.github/workflows/ci.yml](.github/workflows/ci.yml)）按路径触发前端检查和[后端分组验证](docs/design/backend-verification.md#github-actions)。每轮并行构建服务与网页，所有默认浏览器场景分片运行，最终由 `result` 汇总。[nightly.yml](.github/workflows/nightly.yml) 定时运行无障碍扫描与依赖审计。[patrol.yml](.github/workflows/patrol.yml) 每周一巡检主线，汇总重复出现的问题和[交付指标](docs/design/delivery-metrics.md)。

---

## Roadmap（路线图）

本轮重点为[陌生业务迁移与连续问数](docs/design/generalization-transfer.md)。新增带范围的占比、每 N 单位换算、同一记录两字段比较、组合筛选和撤销修改。自动建模按原始表头、字段角色及整批核查提出建议，需人工确认后发布。新业务首次验证、已揭晓材料回归及未复核项分别记录。

[W7 答案核验和财务对账](docs/design/w7-answer-trust.md)已接入问数、看板、订阅、告警和经营报告。通过「数据集 → 财务对账」核验独立控制数。通过「数据集 → 业务对象」建立对象、事件、属性及有时间约束的关系，复核发布包后在「问数 → 对象问数」使用。[W8 使用说明与边界](docs/design/w8-business-ontology.md)列出数据校验与启用条件。

[陌生业务泛化与自动建模的六项 P0](docs/design/generalization-p0.md)已有首批实现。文件可从原始字段生成[建模建议](docs/design/generalization-modeling-delivery.md)，经人工核实、保存和发布后，可使用[口语问数与目录候选](docs/design/generalization-language-delivery.md)、[条件计算和连续追问](docs/design/generalization-query-delivery.md)。[独立验证工具](docs/design/generalization-validation-delivery.md)分开评估辅助建模和已确认模型，不改变自动化准入。长期方向见 [W7–W11 产品路线图](docs/design/product-roadmap.md)与[主线能力盘点](docs/design/roadmap-audit.md)。以下勾选表示主体能力已交付，实际使用范围见各模块说明。

[上一阶段四项 P0 联合设计与并行计划](docs/design/p0-delivery-design.md)涵盖跨入口口径保护、独立评测、月度目标版本和经营进度。第一、二阶段已实现[转用保护](docs/design/w76-implementation.md)、[配对评测](docs/design/w77-implementation.md)、[月度目标版本接口](docs/design/w91-implementation.md)和[经营进度试点接口](docs/design/w92-implementation.md)。目标接口默认关闭。试点可使用目标管理、进度问数、只读看板组件和[问数留出评测](docs/design/w77-stage-two.md)。

- [x] **核心闭环（v1）**：统一语义层与语义查询协议（SemQ，`semq/v1`）编译器（H2 / PostgreSQL / MySQL / StarRocks / Doris）、多轮问数与对话分流、连续归因 DAG + 隔离审查 Agent、自助分析、交互看板（下钻/联动/导出/版本历史）、指标双人评审、行列权限与脱敏预览、数据新鲜度、按人算权订阅与组合异常告警
- [x] **高级分析与治理（第二阶段）**：自由布局画布、多页签与大屏轮播、分析级聚合/窗口/LOD 计算字段（支持带入看板表格按人重算）、交叉表层级小计与转置、指标分级会签、定时生效与生命周期管理
- [x] **语义智能与图谱（第三阶段）**：本地/远程 Embedding 与 pgvector 语义检索、两层指标关系图谱与发布前 Neo4j 影响分析、[图谱辅助问数](docs/design/graph-assist.md)与[归因](docs/design/graph-attribution.md)（默认影子模式）、Java 内置时序预测/MAD 异常检测/置换检验、MCP Streamable HTTP
- [x] **企业集成与演进（第四阶段 & 本体闭环）**：SQL Server / ClickHouse / Oracle 直连与外部快照定时刷新、账号管理与 OIDC 单点登录、企微/钉钉/飞书/Webhook 推送与经营周报人工复核、部门层级树与入组审批、移动端阅读、业务词义组合/向量召回与在线管理、概念治理双人审批、自动建模、知识缺口持续进化与单表实体消歧
- [x] **结果正确性、租户边界与问数扩展（W0–W3）**：归因完整时间窗、上一等长周期对比、对比期缺数据说明，数据集/维度/指标按租户隔离，跨指标比例、占比环比、变化排名、连续涨跌、节假日/工作日，自动选数据集（默认影子模式）、关联数据集与明细追问
- [x] **权限治理与主动分析（W4–W5）**：带有效期的临时授权、导出权限与导出人标记、行规则排除与限制条件、SSO 用户组映射，告警自动归因（默认关闭）、异常恢复跟踪、逐层定位、日报/周报/月报按收件人权限生成
- [x] **数据接入与看板体验（W6）**：外部接口分页与增量快照、小时级与分区时效、延迟影响追踪、数据质量检查、交叉表与计算字段图表上看板、自由下钻与跨看板跳转、Oracle 直连（驱动由部署方安装，待真实库验证）
- [x] **答案核验与业务本体（W7–W8）**：质量摘要与自动结论控制、历史依据与受限重算、月度财务对账、对象建议与治理、显式对象查询、历史关系校验、发布包与效果统计
- [x] **口语问数与临时计算**：字段平均、条件占比、状态计数、按计算结果排序，见[计算边界](docs/design/temporary-calculations.md)
- [ ] **试点可信度**：跨入口保留口径、独立业务盲测与告警回放、财务冻结控制数签认。合成练习题继续用于工程回归，见[盲测流程](docs/design/business-blind-validation.md)
- [ ] **经营目标与业务协作扩展**：目标缺口的分层拆解、受控自然语言对象路径、多步经营问题、任务指派与到期复查
- [ ] **智能业务建模扩展**：复杂公式模板、宽目录召回、关系凭证持续复检。已有[查询字段血缘](docs/design/field-lineage.md)
- [ ] **归因与权限的后续扩展**：比率/计算指标归因、数值筛选归因、情景模拟，敏感导出审批，通讯录接口同步
- [ ] **更多数据与展示形式**：文件导入突破单文件 5 MB / 1 万行、跨数据源关联、季报与自定义报告模板、地图/漏斗/桑基/瀑布图、嵌入式 BI、移动端编辑

---

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。欢迎提交 Issue、讨论设计或发起 Pull Request！
