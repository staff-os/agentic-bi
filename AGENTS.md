# AGENTS.md — 智析 BI（agentic-bi）仓库协作与工程指南

> **项目定位**：基于可演进语义本体的企业级 AI 数据智能体（Agentic BI）。

本文件为所有在 `bi-platform` 仓库中协作的开发者与 AI Agent 提供全局架构边界、UI 设计规范引用与交付门禁。子模块规范见 [`frontend/AGENTS.md`](./frontend/AGENTS.md) 与 [`e2e/AGENTS.md`](./e2e/AGENTS.md)。

## 1. 仓库结构

- `backend/`：Spring Boot 4（Java 21）模块化单体后端（语义查询协议 SemQ / `semq/v1`、Apache Calcite、快慢双路径 Agent、隔离审查 `bi-review`、行列级权限引擎）
- `frontend/`：React 19 + TypeScript + HeroUI v3 + Tailwind CSS v4 + ECharts 6 前端工作台
- `e2e/`：Playwright + Cucumber 端到端与 WCAG 2.1 AA 无障碍回归套件
- `docs/`：架构与功能设计文档（`docs/design/`）、按领域划分的回归规则（`docs/regression/`）、OpenAPI 接口契约（`docs/api/`）与演示截图/架构图资产（`docs/assets/`）

## 2. UI 设计系统强制约束

进行任何前端界面开发、样式调整或组件重构前，**必须先阅读**：
1. 根目录 [`DESIGN.md`](./DESIGN.md)：**石墨极简（Monochrome Graphite）** 设计 Token、85/10/5 色彩克制定律、双栏研报架构（Dialogue + Research Artifact）规范。
2. [`frontend/AGENTS.md`](./frontend/AGENTS.md)：HeroUI v3 / Tailwind v4 类名防碰撞规则、表单排版 5 条铁律、E2E 语义钩子清单。

**核心红线**：
- 严禁回退为高饱和蓝气泡、多色亮绿「完成」药丸堆砌或无层次灰框布局；一切颜色必须绑定 `src/styles/tokens.css` 语义变量。
- 对话区底部 `Composer` 必须采用零遮挡停靠布局（`shrink-0`），不得浮盖裁切对话正文。
- 所有改动必须完整保留 `docs/design/ui-design-system.md` 第 5 节列出的无障碍角色与 E2E 语义类名。

## 3. 跨领域红线

以下规则适用于所有改动，细则见对应领域文档。

- **租户与权限**：为用户执行的代码经 `SemanticRepository.current(scope)` 或 `forTenant` 读取语义模型，不得用无参 `current()`。管理员角色不得跨租户。不得放宽 `ResultStore.get` 的所有者校验。错误提示不得带出其他租户或无权查看对象的名称。
- **先确认再取数**：条件没读懂、有歧义或缺少证据时追问或停止，不得忽略条件、替用户选择或扩大数据范围。确认前不得执行结果查询。
- **不写特判**：不得按题号、原句、业务专名、固定数据或测试环境写分支。冻结题集、标注和期望不得按结果修改，首测与回归成绩分开报告。
- **计算口径**：贡献度、合计和试算须读取全部行，不得用预览行。数据取不全时必须注明或拒绝。
- **敏感内容不入库**：凭据、业务行、模型权重、盲测题目与逐题成绩不得提交。会话原文、评论和业务行不得复制进信号、候选、审计或外部索引。
- **测试隔离**：模型、邮件、推送和身份系统使用回环替身，数据库使用隔离库，不得连接真实供应商或真实收件人。
- **契约与快照**：接口或 SQL 快照变化先审阅差异，不得自动接受。可空访问器先取局部变量再判空使用，按业务约定区分必填值与空集合。

## 4. 按改动范围读取回归规则

**动手前先读命中的领域文档**，跨领域改动读取全部命中项。拿不准时用类名、标签或功能名在 `docs/regression/` 搜索。

| 改动范围 | 必读 |
| --- | --- |
| 问句解析、条件与指标绑定、计算、默认时间、单表识别、语言包、陌生业务、自动选数据集 | [问数理解与计算](docs/regression/nlq.md) |
| 意图分流、澄清与编辑、会话与事件流、限流、对象问数、上传文件问数、模型接入与切换、跨入口复用、经营目标 | [对话、澄清与会话](docs/regression/dialogue.md) |
| 业务词义、概念治理、已验证问句与口径沉淀、持续进化、图谱辅助问数、向量检索、SQL 规则采纳 | [词义、图谱与持续学习](docs/regression/semantics.md) |
| 自动建模与整库建模、数据集和指标目录、口径评审与生效日期、分段底表、业务对象、血缘、影响分析 | [建模、指标与血缘](docs/regression/modeling.md) |
| 数据源、JDBC 与 SQL 方言、连接池、同步、外部快照、文件导入、更新时效、质量检查、节假日 | [数据源、同步与数据质量](docs/regression/datasource.md) |
| 看板、归因与审查、预测与异常检测、消息、告警、订阅、周报、企业推送、自动化准入 | [看板、归因、告警与周报](docs/regression/analysis.md) |
| 租户归属、指标试算、行列权限、结果缓存与导出、账号与单点登录、运行诊断、估价与预算 | [租户、权限、账号与运行诊断](docs/regression/platform.md) |
| `scripts/nlu`、`scripts/p4`、语义 IR 与多语言意图实验、盲测 | [多语言实验与盲测](docs/regression/experiments.md) |
| 测试基类、`backend/verify.mjs`、CI、预检与钩子、镜像与部署、无人值守、Agent 评测 | [测试基座、CI 与交付工具](docs/regression/engineering.md) |

推送前的预检只做快速检查，完整后端验证、前端单测和默认浏览器套件由 CI 执行。领域文档中的测试清单须在开发时先行回归。**以下专项预检和 CI 都不会执行，命中时须另跑并在交付说明中报告**：

- `-Dbi.eval.nlu=true` 对照，以及 OFF、SHADOW、ACTIVE 的逐题比较
- `scripts/nlu`、`scripts/p4`、`scripts/observability` 的 Python 单测，`deploy/observability` 的 `promtool` 检查
- `@axe`、`@wcag-aa` 无障碍场景与 `@external-model` 真实模型场景
- 真实 Oracle、pgvector、Neo4j、向量服务和 StaffOS 登录验证

常用流程见技能：报障排查 [bi-triage](.agents/skills/bi-triage/SKILL.md)、功能验收 [bi-verify](.agents/skills/bi-verify/SKILL.md)、并行交付 [bi-delivery](.agents/skills/bi-delivery/SKILL.md)、问数盲测 [bi-blind](.agents/skills/bi-blind/SKILL.md)、Agent 评测 [bi-agent-eval](.agents/skills/bi-agent-eval/SKILL.md)、无人值守 [bi-unattended](.agents/skills/bi-unattended/SKILL.md)。新增、调整 E2E 路径须同步[功能地图](.agents/skills/bi-verify/references/map.md)。技能只改 `.agents/skills`，再运行 `node scripts/sync-skills.mjs` 更新 Claude Code 读取的 `.claude/skills` 副本。

## 5. 构建与验证门禁

**推送与建 PR 自动预检**。按[预检手册](docs/design/pre-pr.md)每个克隆首次运行 `node scripts/pre-pr.mjs --install-shared 测试机SSH别名`，对所有工作树生效。仅向授权测试机发送已审阅的本项目提交。提交候选后执行 `node scripts/pre-pr.mjs --auto`，普通推送由 pre-push 核验版本，缺有效报告自动执行。获准建 PR 时统一用 `node scripts/pre-pr.mjs --create "标题" 仓库外正文文件`。修复、变基或主线更新后重新预检。改动预检、CI、测试编排或数据库容器测试时自动执行完整预检，也可用 `--full` 主动执行。CI 的 `result` 通过后才能合并。不得跳过钩子、直接创建 PR 或拿 `--quick`、旧报告放行。[领域文档](#4-按改动范围读取回归规则)中的专项预检未覆盖时另跑。

合并前后端必须覆盖 SpotBugs、契约、SQL 快照和 Docker 测试。

- **前端门禁**（在 `frontend/` 下执行）：
  ```bash
  npm run check   # prettier + eslint(--max-warnings 0) + tsc + vitest(含 formGuardrails)
  npm run build   # 生产构建校验
  ```
- **后端验证**（如改动 Java 代码）：在 `backend/` 执行快速门禁 `./mvnw -B -ntp validate spotless:check checkstyle:check`（涵盖 Maven Enforcer JDK 21+/Maven 3.9.6+/禁重复依赖、Spotless `google-java-format` AOSP 4 空格格式化——绑定在 `compile` 阶段自动检查——与 Checkstyle 含 EOF LF 校验；根目录提供 `.editorconfig` 统一缩进与换行），以及 `mvn test` 或对应模块测试。
- **仓库文本与配置门禁**（在仓库根目录执行，CI `guards` 车道自动运行）：
  ```bash
  node scripts/check-text-hygiene.mjs       # 全仓文本 LF 换行与 EOF 换行检查（--fix 自动修复）
  yamllint -c config/lint/.yamllint.yml .   # YAML 结构与格式校验
  ```
  同时 CI 运行 `codespell`（白名单见 `config/lint/.codespell.ignorewords`，忽略路径见 `config/lint/.codespell.skip`）、`scripts/no-new-violations.mjs` 与 `gitleaks`。

  修改本文件或 `docs/regression/` 时另跑 `node scripts/check-agents.mjs`，核对根文件体积、文档链接、测试类和场景标签。

## 6. 文档维护

- 新增、修改或重构功能与设计系统后，同步核查并更新 `DESIGN.md`、`docs/design/`、`docs/regression/` 及 `README.md`，避免文档与代码漂移。
- **新的回归规则写入对应的 `docs/regression/` 文档，不写进本文件**。同一主题合并到已有小节。本文件只收录跨领域红线、路由和通用门禁，上限 12 KB。
