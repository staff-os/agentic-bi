# frontend 前端工程、视觉设计与表单排版约束

本文件定义 `frontend`（React 19 + HeroUI v3 + Tailwind CSS v4）的硬性工程规则与视觉落地规范，任何新建或修改前端页面、对话研报视图、弹窗与表单的改动都必须同时遵守本文件与根目录 [`DESIGN.md`](../DESIGN.md)。

## 1. 严禁与 HeroUI v3 / Tailwind v4 类名碰撞

- `@heroui/styles` 导出了无前缀的结构类名（如 `.radio { display: flex; flex-direction: column }`、`.radio-group`、`.checkbox`、`.fieldset`、`.chip`、`.badge`、`.tabs`、`.label { color: var(--foreground) }`），Tailwind v4 导出了 `.grid`、`.collapse`、`.table` 等工具类。
- **硬规则**：
  - 原生单选/复选选项一律使用 `.bi-choice-group` + `<label className="bi-choice">`，**禁止**在自研原生标签上使用 `.radio`、`.radio-group`、`.checkbox`、`.checkbox-group`、`.fieldset`；在深色/反色按钮内部避免裸用 `.label`（如必须保留须显式继承 `color: inherit` / `text-current`）。
  - 新增公共样式类必须使用 `bi-` 前缀命名空间（如 `.bi-form-grid-2`、`.bi-inline-row`、`.bi-link-btn`、`.bi-split-workspace`、`.bi-artifact-pane`）。
  - 该约束由 `src/lib/formGuardrails.test.ts` 在 `npm run check` 时自动扫描并阻断违规代码。

## 2. 表单排版 5 条铁律

1. **多列带标签表单行必须顶部对齐**：凡包含 `<Field>` 或 `<label>` 的多列行，统一使用 `.bi-form-grid-2` / `.bi-form-grid-3`（`align-items: start`）或 `.row` / `.field-row`（`align-items: flex-start`）。**禁止**对包含 `<Field>` 的行使用 `align-items: flex-end` 或 `center`，否则一列出现 `hint` 或 `error` 时会导致左右输入框上下错位。
2. **单选与复选必须同行水平排布**：使用 `.bi-choice-group` 包裹多个 `.bi-choice`，每个 `<label className="bi-choice">` 内放 `<input type="radio|checkbox" />` 与文案；单选/复选圆点固定 `1rem × 1rem`、`flex-shrink: 0`。
3. **表单区块必须视觉分组**：较长表单使用 `<fieldset>` + `<legend>`（或圆角背景卡片分组）划分「基本信息 / 计算方式 / 过滤条件 / 展示」等逻辑块，子分区（如口径条件列表）有独立的标题行与清晰上下留白。
4. **区分「无标签单行控件条」与「带标签字段 + 按钮行」**：
   - 筛选条件、关联键等无标签横向控件条使用 `.bi-inline-row`（`align-items: center`）；
   - 左侧带 `<label>` 字段 + 右侧独立操作按钮（如“上周拆分维度 + 试算”）使用 `.bi-field-action-row`（`align-items: flex-end`，且左侧字段不挂底部的 `hint`）。
5. **所有表单控件、原生弹窗与详情子页统一受设计系统约束**：
   - 表单外观统一在 `bi-components.css` 定义。页面只指定宽度与图标留白，紧凑控件用 `bi-input-sm` 或 `BiSelect size="sm"`。多选列表不加下拉箭头。问数正文输入框保留 `bi-composer-input`，由外层绘制焦点。调整控件时回归 `@form-controls`、`@dialog-layout` 和无障碍场景。
   - 原生 `<select>` 优先使用 `BiSelect`；所有表单容器、表格内联编辑器（`table.fields` / `table.values`）与分析台（`.field-list` / `.config-zones`）内的 `<input>` / `<select>` / `<textarea>` 必须命中 `bi-components.css` 样式规则并具备 `min-width: 0`，禁止出现未美化的浏览器原生控件或横向溢出容器。
   - 业务弹窗统一使用 `BiDialog`。新增、编辑等标准操作传 `action`，通过 `form` 指向正文表单或使用 `onPress`。多操作场景使用 `footer`，避免把整页操作放在滚动正文中。保留原有可访问名称，提交时传 `busy`。改动后回归 `@dialog-layout`、`@business-object` 和相关业务场景。移动导航仍使用独立抽屉。
   - 结构化属性网格 `<dl className="props">` 必须用 `<div>` 包裹每一组 `<dt>` + `<dd>`，避免 CSS Grid 将标签与值拆散到不同列；所有旧/混合治理子页须收敛在 `14px` 正文基准（`h3` `15px`、`h4` `13px`、说明/辅助 `12px–13px`），不得受 Tailwind Preflight 影响退化为 `16px` 零边距排版。
   - 以上规则已纳入 `src/lib/formGuardrails.test.ts` 自动化静态扫描门禁。

## 3. 石墨极简（Monochrome Graphite）视觉与双栏研报规范

详见 [`DESIGN.md`](../DESIGN.md)，落地时必须遵守以下约束：

1. **85 / 10 / 5 色彩克制**：
   - 所有界面表面、边框、侧栏与辅助信息绑定 `tokens.css` 的石墨中性变量（`--background` / `--surface` / `--surface-secondary` / `--border` / `--separator`），禁止散写硬编码色值。
   - 浅色主控操作使用 `--accent`（纯墨黑 `#18181B`），语义点缀（数据限定芯片、核验盾牌、研报眉标、正向增长）使用 `--bi-teal`（矿石青 `#0F766E`），异动/错误仅在真实数据信号与左侧 3px 锚线上使用 `--danger`（绯红 `#BE123C`）。
   - 深色模式保持统一深海蓝灰（Hue 222）四级微层叠表面与降饱和语义色，同时兼容 StaffOS `blue-nssa` 主题。
2. **双栏研报架构（`ChatView` + `ResearchArtifactPane` + `CaliberLineageView`）**：
   - 会话产出 `report`、`review` 或带结果集的 `answer` 时，桌面宽屏支持双栏展示：左栏承载安静对话、极简步骤时间线与停靠式 `Composer`；右栏承载可切换的 `归因研报` / `明细数据` / `口径溯源` 研报画布，并支持随时收起/展开（会话标题行的「研报视图」展开，研报栏内的按钮收起，窄屏为「返回对话」）。
   - `口径溯源` 统一复用 `CaliberLineageView`（同步复用于自助分析 `AnalysisResult`），采用三层渐进结构展示指标口径定义、查询时间/权限边界、字段血缘图和明细表（按步骤独立展示，物理信息仅在有权的技术模式显示）及默认折叠的编译 SQL（带值预览/参数化切换），并打通慢路径研报的分步取数链路。
   - **禁止**把 `Composer` 设为绝对定位盖在滚动内容上方；必须保持 Flex 底部停靠（`shrink-0` + 细线上边界），保证零文字裁切。
   - **禁止**在 `PlanCard` 步骤列表重复堆砌高饱和绿色大胶囊；使用克制的竖线时间轴 + 低调状态文字标签。
3. **全局入口只在侧栏，页面右上角只放本页操作**：
   - 禁止恢复全局顶栏，或在页面里另放主题、消息、账户入口。账户相关操作加到 `AccountMenu`，次要页面操作用 `ActionMenu` 收进「⋯」。
   - 修改侧栏、账户菜单或移动端标题条时，核对展开、收起、`≤ 760px` 抽屉和嵌入 StaffOS 四种状态，并回归 `AccountMenu.test.tsx`、`@accounts` 和 `@phase-four`。
4. **E2E 与无障碍契约保护**：
   - 简短二次确认统一使用 `ConfirmDialog`，复用 `BiDialog` 的取消、关闭和提交保护。回归 `@action-confirm`、`@dashboard-versions`、`@business-object`、`@goal-versions`，核对取消保留编辑、嵌套弹窗的焦点回退、必填校验和草稿覆盖提醒。
   - 已保存对象的删除确认使用 `DeleteDialog`。改动组件时回归 `@delete-confirm`、`@datasource-connection`、`@holidays`、`@models` 和 `@operations`，核对对象名称、删除后果、取消与 Esc 的焦点回退以及提交期间的防重复操作。
   - 任何视觉改版不得移除或破坏既有语义类名与可访问名称：`.conversation-head`、`.bubble.user`、`.user-message`、`.turn`、`button.session`、`.kpi-value`、`.page-head`、`.lineage`、`.follow-up`、`.conclusion`、`li[data-status]`、`.mono`、`.tag`、`.badge`、`@ 选择数据`、`☆ 收藏` / `★ 已收藏`、`← 看板`、`← 分析`。

## 4. 交付前必跑门禁

- 每次改动后必须执行 `npm run check`（包含 Prettier、ESLint、TypeScript 类型检查与含 `formGuardrails.test.ts` 的 Vitest 单测）及 `npm run build`。
- ESLint 对产品代码启用需要类型信息的规则：Promise 必须等待或用 `void` 标明忽略，`switch` 须处理全部取值或写 `default`，`any` 不得直接赋值。新代码用类型判断收窄取值，不再增加 `as` 断言。删除旧断言后运行 `npm run lint:prune`，见[检查手段](../docs/regression/engineering.md#红线与检查手段)。
- 涉及视觉或布局改动时，必须在真实浏览器中核验浅色（石墨极简）与深色（深海曜石）两套主题，确保无重叠、无裁切、无控制台报错。
- E2E 无障碍扫描（`e2e/features/step-definitions/accessibility.steps.ts`）会自动执行 8 项运行时几何布局不变量校验（含单选方向、同行字段顶边对齐与控件溢出检查）。
