# 前端 UI 设计系统（HeroUI v3 + Tailwind CSS v4）

本文档说明 `frontend` 的现代 UI 架构、三套 StaffOS 门户主题映射、公共组件原语、ECharts 主题联动以及 E2E/无障碍契约。

## 1. 技术栈与样式分层

- **组件与样式底座**：`@heroui/react`（v3，原生支持 React 19 与 React Aria Components）+ `@heroui/styles` + `tailwindcss`（v4，`@tailwindcss/vite`）
- **图标体系**：`lucide-react`（全面替代早期 Unicode 字符图标）
- **数据可视化**：ECharts 6（SVG 渲染）+ `src/lib/chartTheme.ts` 三主题动态适配
- **样式入口与层级**：`src/styles/app.css` 按 `@layer theme, base, components, utilities;` 组织：
  - `src/styles/tokens.css`：品牌主色、企业级 BI 密度参数与三套门户主题变量映射
  - `src/styles/bi-components.css`：数据表、弹窗、原生下拉、语义徽标、提示横幅等通用原语样式
  - `src/styles/bi-modules.css`：企业治理子页面、分析台配置区、看板全屏/打印等模块样式
  - `src/styles/mobile.css`：移动端（`≤ 760px` / `≤ 1120px`）导航抽屉、对话与研报切换及看板组件目录样式
  - `src/styles/impact.css`：影响范围面板与引用路径列表样式（由 `ImpactPanel.tsx` 按需引入）

## 2. 三套 StaffOS Portal 主题映射

完整色彩克制规范与双栏研报设计语言详见根目录 [`DESIGN.md`](../../DESIGN.md)。`src/lib/portal.ts` 中的 `applyPortalTheme(theme)` 同时维护 `<html>` 的 `data-theme` 属性与 `light`/`dark` 类名：

| 主题值 | `<html>` 类名 | 设计定位 | ECharts 联动 |
| :--- | :--- | :--- | :--- |
| `light` | `.light` | **石墨极简（Monochrome Graphite）**：90% 纯中性石墨灰底 + 墨黑主控（`#18181B`）+ 单点矿石青（`#0F766E`）+ 绯红数据异动信号（`#BE123C`） | `chartTokens('light')` |
| `dark` | `.dark` | **深海曜石（Executive Midnight）**：Hue 222 深海蓝灰四级微层叠表面 + 柔和天际蓝主色（`#3B82F6`）与降饱和语义色 | `chartTokens('dark')` |
| `blue-nssa` | `.light` | StaffOS NSSA 企业蓝主题（`#165dff` 品牌蓝 + 冷白淡蓝画布） | `chartTokens('blue-nssa')` |

- 不设全局顶栏，无论处于「我的」还是「企业」空间，都是**左侧可折叠工作栏 + 右侧主区**。独立运行（非 iframe 嵌入）时，侧栏顶部展示品牌标识和「我的 / 企业」切换，中部是「我的导航 + 历史记录」或「企业导航」，底部同行显示消息铃铛和账户菜单（`AccountMenu`：三主题切换、修改密码、退出登录）。嵌入 StaffOS 门户（`isEmbeddedInPortal()` 或 `PORTAL_INIT.hideChrome = true`）时使用同一侧栏，只去掉品牌和账户，避免与门户顶栏重复，主题由门户下发。铃铛位于账户右侧，收起侧栏后移到账户上方。未读时显示小圆点，按钮标题与可访问名称包含未读数。
- `Chart.tsx` 通过 `MutationObserver` 监听 `html[data-theme]` 与 `class` 变化，实时切换图表调色板、坐标轴、虚线网格和悬浮 Tooltip 质感。

## 3. 公共 UI 原语（`src/components/ui/`）

- `PageShell`：**全站唯一的标准页面外框容器**（`w-full max-w-[1360px] mx-auto px-6 py-6`，带 `.bi-page-shell` 钩子）。除「问数」对话阅读列外，所有个人空间与企业治理页面必须统一包裹在 `PageShell` 中，禁止各页面自行拼写 `max-w-4xl`/`max-w-6xl`/`max-w-7xl` 或漏写 `w-full`。
- 输入框、文本域、日期时间控件和下拉框由 `bi-components.css` 统一处理悬停、聚焦、禁用、只读及校验失败状态。单行控件默认高 38px，表格内联编辑和紧凑控件高 32px。文件选择保留系统文件对话框，长文件名不撑开表单。
- `BiSelect` 保留原生 `<select>` 和键盘操作。普通单选下拉与 `BiSelect` 使用同一枚主题箭头。多选和列表模式保留多行高度，不显示下拉箭头。
- 单选框和复选框使用原生输入，选中标记分别为圆点和勾号，半选为横线。系统强制配色时恢复原生选择控件。用 `@form-controls` 验证三种主题、窄屏、方向键、空格键、错误描述和禁用态。
- `BiDialog`：统一管理模态、焦点、Esc 和关闭按钮。标题、滚动正文和操作区分别为 `.bi-dialog-head`、`.bi-dialog-body`、`.bi-dialog-footer`。
  - 新增和编辑的主按钮使用 `action={{ label: "保存", form: formId }}` 关联表单，保留回车和浏览器校验。无需表单时用 `onPress`。通过 `action.error` 展示提交错误，字段提示仍跟随控件。
  - 需要测试连接、试算或审批等多项操作时使用 `footer`。只读详情可省略底栏。通过 `wide` 展示宽表和对照内容，`fullscreen` 用于全屏图谱，`compact` 用于简短确认。
  - 提交期间传 `busy`，避免重复提交和意外关闭。嵌套的确认弹窗关闭时，外层详情保持打开。
- `PageHeader`：统一页面标题区（保留 `.page-head` 语义钩子，支持返回按钮、状态徽标与右侧操作组）。
- `StatusChip`：基于 HeroUI `Chip` 的语义状态标签（附带 `.badge` 类钩子）。
- `EmptyState`：统一的空数据展示表面。
- `ActionMenu`：页面次要操作的下拉菜单（`role="menu"`，支持方向键、Home/End 和 Esc，关闭后焦点回到按钮），用于看板的「分享」和「⋯」。

## 4. UI 工程防线与表单排版规范（避免样式与布局回归）

为避免 Tailwind v4 / HeroUI v3 共存及多页面迭代再次出现“宽度不一、弹窗贴左上角、表头错位、单选纵向堆叠、带提示字段上下错位、按钮隐藏、组件色被覆盖”等问题，所有前端改动需遵守以下硬性防线（详见 [frontend/AGENTS.md](../../frontend/AGENTS.md)）：

1. **统一容器原语**：新建或重构页面必须复用 `PageShell`、`PageHeader`、`BiDialog`、`BiSelect`，不得在业务页面手写零散容器宽度或裸 `<dialog>`。
2. **禁止与 Tailwind v4 工具类及 HeroUI Slot 撞名**：
   - 禁止新增与 Tailwind 核心工具类同名的语义类（如 `.collapse`、`.grid`、`.table`、`.hidden`、`.block`）；遗留 `table.grid` 已在 `bi-components.css` 强制 `display: table !important;`。
   - **禁止在自研原生表单上使用与 HeroUI v3 冲突的组件类名**（如 `.radio`、`.radio-group`、`.checkbox`、`.checkbox-group`、`.fieldset`）。HeroUI `.radio` 默认 `flex-direction: column`，直接用于 `<label className="radio">` 会导致圆点与文案上下错乱；原生单选/复选必须统一使用 `.bi-choice-group` + `.bi-choice`。
   - 自定义 `.chip` / `.badge` 规则必须加 `:not([data-slot='chip'])`，防止覆盖 HeroUI `<Chip>` 的语义背景色。
   - 随主题切换的容器避免在 `background-color` 上挂 `transition-all`，改用 `transition-[color,border-color,box-shadow]`，防止深浅主题切换瞬间出现白底闪烁。
3. **表单排版 5 条硬规则**：
   - **顶部对齐**：包含 `<Field>` 的多列表单行必须使用 `.bi-form-grid-2` / `.bi-form-grid-3`（`align-items: start`）或 `.row` / `.field-row`（`align-items: flex-start`），严禁 `align-items: flex-end`，确保一列带 `hint`/`error` 时左右输入框顶边严格对齐。
   - **行内单选/复选**：使用 `.bi-choice-group` + `.bi-choice`，保证控件与文案同行水平居中对齐，图标不拉伸。
   - **分组边界与留白**：多区块表单通过 `<fieldset>` / `<legend>` 或圆角卡片分区，口径条件等嵌套列表使用独立子区块（`.metric-subblock` 或圆角卡片）与顶部操作行。
   - **单行控件条与操作行分离**：无标签筛选条件/关联键行使用 `.bi-inline-row`（`align-items: center`）；左侧带标签下拉 + 右侧按钮行使用 `.bi-field-action-row`（`align-items: flex-end`）。
   - **控件全覆盖与防溢出**：所有表单容器、内联编辑表格（`table.fields` / `table.values`）及分析工作台（`.field-list` / `.config-zones`）内的 `<input>` / `<select>` / `<textarea>` 必须统一套用 `bi-components.css` 令牌样式并设置 `min-width: 0`。
   - **弹窗与详情字号**：业务组件通过 `BiDialog` 放置内容，所有旧/混合治理详情子页统一以 `14px` 为正文基准（`h2` `20px`、`h3` `15px`、`h4` `13px`、辅助说明 `12px–13px`），错误提示统一复用 `.notice.bad` / `p.error[role='alert']`，`<dl className="props">` 必须用 `<div>` 成对包裹 `<dt>` 与 `<dd>`，防止 Tailwind v4 Preflight 清空边距后造成字号倒挂或元素粘连。
4. **静态单测 + E2E 运行时双门禁**：
   - 静态门禁：`frontend/src/lib/formGuardrails.test.ts` 在每次 `npm run test` / `npm run check` 时自动扫描 TSX 禁用类名、绕过 `BiDialog` 的独立弹窗、`<dl className="props">` 成对包裹，并校验核心表单与子页排版 CSS 规则。
   - 运行时门禁：`e2e/features/step-definitions/accessibility.steps.ts` 在每次 WCAG AA 扫描时同步校验 8 项几何不变量：
     - `.bi-page-shell` 宽度等于 `min(parentWidth, 1360px)`（误差 ≤ 8px）；
     - 所有可见 `<table>` 保持 `display: table` 且 `thead` 宽度与表格一致；
     - 所有打开的 `dialog[open]` 水平居中且不超出视口上下边界；
     - 侧栏折叠按钮不可被 `visibility: collapse/hidden` 隐藏；
     - 数据集星型表关系图 `svg.star rect.node` 不得退回纯黑填充 `rgb(0, 0, 0)`；
     - 所有原生单选/复选标签 `flexDirection` 不得为 `column`；
     - 同一视觉行内并排的多个 `.field` 顶边偏差 `≤ 4px`；
     - 表单控件右边界不得超出所在 `form` / `dialog`（误差 `≤ 4px`）。
5. **旧样式迁移全量对照 + 交付前真实浏览器截图核验**：清理或重构全局 CSS 时必须对照 TSX 中引用的旧类名防止漏迁；涉及布局、弹窗、表单、主题或全局 CSS 改动时，必须通过真实浏览器核验核心页面与表单弹窗后再发布。

## 5. 无障碍与 E2E 语义契约

口径治理通过「治理模块」导航切换六个工作区，当前项使用 `aria-current`。待办保留 `评审「指标名」v版本`、沉淀卡片 `listitem`、反馈表 `.feedback-table` 和原操作名称。对话沉淀转为评审后按版本去重，原卡片从「沉淀记录」打开。自动化准入用原生 `details` 展示启用条件，折叠时保留满足项数与总数。

后续迭代修改 UI 时需继续维持以下契约，避免破坏 WCAG 2.1 AA（`@axe-core/playwright`）与既有 35 套 Cucumber 特性文件：

- 表单筛选与配置下拉继续使用原生 `<select>`（推荐 `BiSelect`），保持 `<label>` 绑定或 `aria-label`。
- 保留既有关键语义类与结构：`.conversation-head`、`.bubble.user`、`.user-message`、`.turn`、`button.session`、`.kpi-value`、`.page-head`、`.db-status`、`.dashboard-page.presenting`、`.lineage`、`.follow-up`、`.conclusion`、`li[data-status]`、`.mono`、`.tag`、`.badge`、`.definition-text`、看板维度筛选 `<details>/<summary>`、`monitor` 操作展开行 `tr.row-actions-line`。
- 保留全局入口的可访问名称：导航「主导航」、`消息`（`.inbox-button`）、`账户：<姓名>`、分组「外观」、`打开导航`。
- 保留特定按钮可访问名称：`☆ 收藏` / `★ 已收藏`、`← 看板`、`← 分析`、`@ 选择数据`。
- `@dialog-layout` 检查长表单在 1440px 和 360px 视口下滚动时的标题和按钮位置、关闭后的焦点、回车提交及取消编辑。
- 放弃修改、版本恢复、回滚、发布及权限变更等简短确认使用 `ConfirmDialog`。保留操作按钮，关闭后焦点回到发起位置。弹窗内按 Esc 只取消当前操作，保留背后的表单、选中版本和详情。页面刷新或关闭标签页时的未保存提醒由浏览器处理。
- 删除已保存的对象使用 `DeleteDialog`，保留各入口的 `dialog` 或 `alertdialog` 角色。读屏可获取对象名称和操作后果。初始焦点避开「确认删除」，取消或按 Esc 后回到删除入口。入口在会话菜单内时，焦点回到「⋯」。提交期间禁用重复提交和关闭操作。
- 会话、常用问题、分析、看板、数据源、数据集、口径草稿、用户组、订阅、告警、报告任务、节假日和模型配置共用这一交互。删除表单条件、调整尚未保存的看板组件等本地编辑操作保留原有交互。
