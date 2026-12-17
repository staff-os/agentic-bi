# bi-web 前端工程与表单排版约束

本文件定义 `bi-web`（React 19 + HeroUI v3 + Tailwind CSS v4）的硬性工程规则，任何新建或修改前端页面、弹窗与表单的改动都必须遵守。

## 1. 严禁与 HeroUI v3 / Tailwind v4 类名碰撞

- `@heroui/styles` 导出了无前缀的结构类名（如 `.radio { display: flex; flex-direction: column }`、`.radio-group`、`.checkbox`、`.fieldset`、`.chip`、`.badge`、`.tabs`），Tailwind v4 导出了 `.grid`、`.collapse`、`.table` 等工具类。
- **硬规则**：
  - 原生单选/复选选项一律使用 `.bi-choice-group` + `<label className="bi-choice">`，**禁止**在自研原生标签上使用 `.radio`、`.radio-group`、`.checkbox`、`.checkbox-group`、`.fieldset`。
  - 新增公共样式类必须使用 `bi-` 前缀命名空间（如 `.bi-form-grid-2`、`.bi-inline-row`、`.bi-link-btn`）。
  - 该约束由 `src/lib/formGuardrails.test.ts` 在 `npm run check` 时自动扫描并阻断违规代码。

## 2. 表单排版 5 条铁律

1. **多列带标签表单行必须顶部对齐**：凡包含 `<Field>` 或 `<label>` 的多列行，统一使用 `.bi-form-grid-2` / `.bi-form-grid-3`（`align-items: start`）或 `.row` / `.field-row`（`align-items: flex-start`）。**禁止**对包含 `<Field>` 的行使用 `align-items: flex-end` 或 `center`，否则一列出现 `hint` 或 `error` 时会导致左右输入框上下错位。
2. **单选与复选必须同行水平排布**：使用 `.bi-choice-group` 包裹多个 `.bi-choice`，每个 `<label className="bi-choice">` 内放 `<input type="radio|checkbox" />` 与文案；单选/复选圆点固定 `1rem × 1rem`、`flex-shrink: 0`。
3. **表单区块必须视觉分组**：较长表单使用 `<fieldset>` + `<legend>`（或圆角背景卡片分组）划分「基本信息 / 计算方式 / 过滤条件 / 展示」等逻辑块，子分区（如口径条件列表）有独立的标题行与清晰上下留白。
4. **区分「无标签单行控件条」与「带标签字段 + 按钮行」**：
   - 筛选条件、关联键等无标签横向控件条使用 `.bi-inline-row`（`align-items: center`）；
   - 左侧带 `<label>` 字段 + 右侧独立操作按钮（如“上周拆分维度 + 试算”）使用 `.bi-field-action-row`（`align-items: flex-end`，且左侧字段不挂底部的 `hint`）。
5. **所有表单控件统一使用设计系统样式**：原生 `<select>` 优先使用 `BiSelect`；所有表单容器内的 `<input>` / `<select>` / `<textarea>` 必须命中 `bi-components.css` 样式规则并具备 `min-width: 0`，禁止出现未美化的浏览器原生控件或横向溢出容器。

## 3. 交付前必跑门禁

- 每次改动后必须执行 `npm run check`（包含 Prettier、ESLint、TypeScript 类型检查与含 `formGuardrails.test.ts` 的 Vitest 单测）及 `npm run build`。
- E2E 无障碍扫描（`e2e/features/step-definitions/accessibility.steps.ts`）会自动执行 8 项运行时几何布局不变量校验（含单选方向、同行字段顶边对齐与控件溢出检查）。
