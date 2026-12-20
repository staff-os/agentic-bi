# DESIGN.md — 智析 BI（agentic-bi）视觉与交互设计系统

> **设计方向：Monochrome Graphite（石墨极简）× Two-Column Research Brief（双栏研报流）**  
> **对标参考**：Palantir Foundry × Vercel Dashboard × Claude Artifacts × 金融资管研报

本文件是 `bi-web` 的唯一视觉与交互设计宪法，定义色彩纪律、表面层级、排版比例、双栏研报架构与组件工艺标准。所有新增或重构 UI 均须严格遵循本规范，并与 [`bi-web/AGENTS.md`](./bi-web/AGENTS.md) 中的工程门禁联动执行。

---

## 1. 核心设计理念

1. **去「后台感」与去「廉价聊天味」**
   - 智析 BI 是面向业务决策者、数据分析师与数据治理专家的 **AI 原生商业智能工作台**，不是娱乐聊天机器人，也不是 90 年代平铺灰框管理后台。
   - 严禁使用高饱和亮蓝气泡、连续堆砌的亮绿状态药丸（如 5 个「完成」绿胶囊）、无意义的彩色装饰渐变或 1px 强对比实线表格框。
2. **85 / 10 / 5 色彩克制定律**
   - **85% 中性石墨结构**：画布、侧栏、卡片、分隔线、次级文字与已完成推理步骤全部收敛在单一中性灰阶中，用轻重字号与明暗层级构建秩序。
   - **10% 主控墨黑 + 单点矿石青**：主按钮与核心激活态使用高对比纯墨黑（`#18181B`）；语义上下文（限定数据集、口径引用、`bi-review` 核验通过徽标、研报眉标）统一使用低饱和矿石青（`#0F766E`）。
   - **5% 纯数据语义信号**：仅在真实数据异动（负向跌幅 `-9.64%`、关键事故单 `INC-2041` 左侧 3px 锚线）使用克制绯红（`#BE123C`），正向增长使用矿石青（`#0F766E`）。非数据元素严禁滥用红绿黄。
3. **双栏研报架构（Dialogue + Research Artifact）**
   - 复杂问数与异动归因采用 **左侧安静对话流 + 右侧固定研报画布（Research Artifact）** 的双栏结构：
     - **左栏（对话与推理流）**：承接用户提问、极简步骤时间线（`anomaly-attribution` DAG）与自然语言叙事；底部采用 **零遮挡停靠式输入框（Docked Composer）**，以 1px 细线与滚动区清晰隔离。
     - **右栏（研报 Artifact 画布）**：将当前焦点轮次提炼为可切换的三个专业视图——`归因研报`（核心结论 + KPI 卡片 + 证据链/图表 + 事故单锚卡）、`明细数据`（表格/步骤算子明细）、`口径溯源`（`bi-review` 隔离审查清单 + 三层渐进式口径与取数字段溯源 `CaliberLineageView`：指标口径定义与时间/权限边界 → 角色化取数字段溯源表（含物理表列与 JOIN 关系，可切换显隐） → 慢路径分步链路与默认折叠的编译 SQL/带值预览），并支持通过顶栏「研报视图」按钮一键展开/收起。

---

## 2. 色彩系统与三主题 Token 矩阵

所有颜色必须通过 [`bi-web/src/styles/tokens.css`](./bi-web/src/styles/tokens.css) 语义变量消费，严禁在 TSX 中散落随机十六进制色值。

### 2.1 默认浅色主题：`light` — 石墨极简（Monochrome Graphite）

| 角色 | CSS 变量 | 色值 | 用途 |
| :--- | :--- | :--- | :--- |
| 画布底色 | `--background` | `#FAFAFA` | 主工作区、对话区背景 |
| 侧栏/次级面 | `--surface-secondary` | `#F4F4F5` | 左侧导航栏、Tab 轨道、代码/数字胶囊底 |
| 浮层/卡片面 | `--surface` | `#FFFFFF` | 顶栏、研报画布、提问卡、弹窗、输入卡 |
| 悬停/三级面 | `--surface-tertiary` | `#E4E4E7` | 悬停态与控件轨道 |
| 主文字 | `--foreground` | `#18181B` | 标题、KPI 数值、正文主墨色 |
| 次级/辅助文字 | `--muted` | `#52525B` | 时间戳、元数据、说明文案（满足 WCAG 2.1 AA 对比度） |
| 细线分隔 | `--separator` / `--border` | `rgba(24,24,27,0.08)` / `0.12` | 轻触即现的结构边界 |
| 主控操作色 | `--accent` | `#18181B`（前景色 `#FFFFFF`） | 新建任务、发送、主 CTA、研报视图激活态 |
| 语义点缀色 | `--bi-teal` / `--bi-teal-soft` | `#0F766E` / `rgba(15,118,110,0.08)` | `@` 数据限定胶囊、`bi-review` 核验徽标、研报眉标、正向增长 |
| 异动警示色 | `--danger` / `--danger-soft` | `#BE123C` / `rgba(190,18,60,0.075)` | 负向异动数值、故障/事故单 3px 左侧锚线、错误态 |

### 2.2 深色主题：`dark` — 深海曜石（Executive Midnight Slate）

统一使用 Hue 222 深海蓝灰四级微层叠表面（拒绝纯黑 `#000` 高反差刺眼），语义色自动降饱和：
- 侧栏 `#0B111E` → 主画布 `#0F172A` → 卡片/研报 `#131D33` → 浮层 `#1A2642`
- 主控色 `#3B82F6`，语义青 `#2DD4BF`，柔和异动红 `#F87171`，柔和核验绿 `#34D399`
- 细线边框 `rgba(148, 163, 184, 0.12)`，暗色模式下不依赖厚重阴影，依靠 1px 微亮轮廓区分层次。

### 2.3 门户兼容主题：`blue-nssa`（StaffOS NSSA 企业蓝）

保留 StaffOS 门户嵌入式集成所需的 `#165DFF` 企业蓝主题映射，确保门户宿主下发 `theme: 'blue-nssa'` 时全量组件与 ECharts 自动联动。

---

## 3. 排版、字号与数字工艺

- **字体栈**：
  - 无衬线正文/标题：`'Inter', -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif`
  - 等宽数据/SQL/代码：`'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace`
- **层级靠字重与明暗，而非堆大字号**：
  - 研报主标题：`20px` / `700` / `-0.025em`
  - 提问卡标题：`16px` / `600` / `-0.015em`
  - KPI 英雄数值：`24px–28px` / `700` / `-0.025em` / 必须附带 `.bi-num`（`font-variant-numeric: tabular-nums`）
  - 区块标题：`13px` / `600`
  - 正文：`14px` / `400` / `line-height: 1.65`
  - 元数据与眉标：`11px–12px` / `500` / `--muted`
- **所有指标数字、百分比、耗时、表格数值列**必须使用 `.bi-num` 或 `.mono`，防止流式刷新时的水平抖动。

---

## 4. 空间、深度与组件规范

1. **深度策略（克制单层细线 + 极轻阴影）**
   - 浅色卡片：`0 1px 2px rgba(24, 24, 27, 0.04), 0 0 0 1px rgba(24, 24, 27, 0.07)`
   - 暗色卡片：`0 0 0 1px rgba(148, 163, 184, 0.13)`
   - 侧边栏与顶栏仅通过 1px `--separator` 划分，不做厚重投影。
2. **关键组件视觉约定**
   - **用户提问块（`.user-message` / `.bubble.user`）**：采用白底极轻阴影的编辑式提问卡片（保留 `.user-message` 与 `.bubble.user` 类名以兼容 E2E），不再使用刺眼蓝底聊天气泡。
   - **分析计划（`PlanCard`）**：采用左侧极细竖线时间轴 + 小圆点状态图标；节点状态以克制的等宽文字标签展示，禁止 5 个高饱和绿色大胶囊同时出现。
   - **归因报告与事件锚卡（`ReportCard` / `ResearchArtifactPane`）**：采用白底/浅灰底卡片 + **3px 左侧强调竖条**（结论用墨黑/矿石青，异常事件单用绯红），取代整块铺满粉红或淡蓝底色。
   - **底部输入栏（`Composer`）**：作为左栏 Flex 底部停靠区块（`shrink-0` + `border-t`），**严禁**以绝对定位浮盖在滚动正文上方造成文字半行裁切。
   - **全站非对话页容器**：继续严格复用 `PageShell`（`max-w-[1360px]`）、`PageHeader`、`BiDialog`、`BiSelect`，遵守 `bi-web/AGENTS.md` 中的表单 5 条铁律。

---

## 5. ECharts 图表联动规范

[`bi-web/src/lib/chartTheme.ts`](./bi-web/src/lib/chartTheme.ts) 的 `light` 调色板与石墨极简体系对齐：
- 主序列：`#18181B`（墨黑）→ `#0F766E`（矿石青）→ `#52525B`（深石墨）→ `#0D9488`（明青）→ `#71717A`（中灰）→ `#BE123C`（异动绯红）→ `#3F3F46` → `#A1A1AA`
- 坐标轴线 `#E4E4E7`，网格线 `#F4F4F5`，悬浮 Tooltip 保持高对比纯白卡片与极细边框。

---

## 6. 原型参考资产

设计演进与配色方案对比原型保存在 [`docs/prototypes/`](./docs/prototypes/)：
- 石墨极简定稿原型：[`docs/prototypes/v1-enterprise-graphite.html`](./docs/prototypes/v1-enterprise-graphite.html)
- 3 套企业配色对比器：[`docs/prototypes/v1-enterprise-themes.html`](./docs/prototypes/v1-enterprise-themes.html)

## 文件导入与经营周报

文件导入复用数据源表单与表树。经营周报位于「我的订阅」第三个页签，按报告内容和发送安排分组，分开展示运行历史与邮件投递状态。时间和尝试次数使用等宽数字。

归因计划在对话和研报中按各自轮次显示进度。提前终止的步骤使用中性标记。没有可用指标的数据集保留说明和禁用的「去提问」按钮，不进入问数选择列表。历史限定失效时显示切换提示。
