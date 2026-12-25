# 字段血缘图（编译期查询血缘与口径溯源）

本文说明查询编译期**字段血缘**的构建原理、数据结构、权限剥离规则以及前端交互设计。它与 [血缘和影响分析](impact.md) 共享「上游来源 / 下游影响」关系面板（`GraphRelations`），但职责边界清晰区分：

- **字段血缘图（本文）**：面向**单次查询或单步归因**的实时编译结果，从编译绑定中确定性还原「来源字段 → 取数规则 → 指标 → 查询派生列」的完整链路，用于问数研报与自助分析的「口径溯源」。
- **企业数据血缘与影响分析（[impact.md](impact.md)）**：面向**已发布/草稿资产定义**的全局静态依赖追踪与发布前影响试编译。

---

## 1. 设计原则

1. **按编译绑定生成，禁止从文本推断**：血缘完全由 [LineageBuilder.java](../../backend/bi-engine/src/main/java/io/staffos/query/compile/LineageBuilder.java) 在 `SemanticCompiler` 编译绑定阶段提取，绝不从白话摘要或 SQL 文本做正则反推。
2. **范围限于本次编译与当前步骤**：图形仅呈现当前查询（或分步研报当前所选步骤）实际参与编译的节点，不可从共同结果节点折返到无关输入。
3. **默认按权限剥离物理信息**：没有 SQL 查看权限的普通用户仅看到业务口径、字段业务名称、取数规则与脱敏提示；后端在响应前彻底剥离物理表名、列名、技术公式、JOIN 条件与绑定参数。

---

## 2. 编译期依赖提取原理（`LineageBuilder`）

```mermaid
flowchart LR
    S["物理/计算字段<br/>DatasetField + DatasetField.inputs"] --> OP["参与操作<br/>MEASURE / CALIBER_FILTER / TIME<br/>GROUP_BY / QUERY_FILTER / ROW_POLICY"]
    OP --> M["原子指标 / 复合指标<br/>MetricTrace + MetricTrace.inputs"]
    M --> D["查询派生列<br/>DERIVED (derived: 前缀)"]
```

1. **建模期直接输入记录**：建模时 `CalcSql` 区分计算字段当前层的「直接引用」与「全部传递引用」，`SpecCompiler` 将直接引用持久化到 `DatasetField.inputs`。查询编译时 `LineageBuilder` 从所属数据集逐层读取可见字段，按 `FieldInput(key, parent, joinCondition)` 生成有向输入边；关联维表字段同时记录关联条件。
2. **字段与操作归属（`FieldTrace`）**：
   - `LineageBuilder.build(...)` 依次收集五类字段参与记录：① 指标度量与口径内置过滤（`addMeasureAndCaliberFields`）；② 时间字段与时间粒度/节假日规则（`addTimeFields`）；③ 分组维度与脱敏标记（`addDimensionFields`）；④ 提问/筛选条件字段（`addQueryFilterFields`）；⑤ 行级权限策略字段（`addRowPolicyFields`）。
   - 同一字段可同时参与多种操作（`operation` 区分求和、计数、分子、分母、分组、过滤、行权等）；`FieldTrace.metricKeys` 标明本次编译中实际用到该字段的原子指标。
3. **指标与派生列（`MetricTrace` & `DERIVED`）**：
   - 复合指标的 `MetricTrace.inputs` 记录其组成的原子指标。
   - 查询派生列（占比、比率、窗口计算、算术表达式）使用 `DERIVED` 角色与 `derived:` 前缀，依赖关系直接取自编译器绑定结果。**只有实际输出的派生列才生成节点**，仅用于筛选的连续变化条件不生成输出节点。
4. **版本与视图边界**：
   - 同一步骤以 `数据集键 + 字段键` 唯一标识字段来源。
   - 旧模型快照缺少 `DatasetField.inputs` 时仅展示已知关系，重新发布数据集后新查询即可生成完整链路。
   - 自定义 SQL 数据集止于视图输出列，不反向解析视图内部 SQL。

---

## 3. 权限边界与脱敏策略

| 角色 / 权限 | 服务端返回内容 | 前端展示模式 |
| --- | --- | --- |
| **普通分析员（无 SQL 查看权限）** | 仅保留业务名称、操作语义、口径白话说明、解析时间范围、行级权限摘要与脱敏标记；**移除**技术公式、物理表列、关联 JOIN 条件和绑定参数 | 仅开放**业务模式**（默认从左向右展示业务字段、取数规则与指标）；隐藏或超密级输入不展开 |
| **有 SQL 查看权限用户** | 额外保留物理表列、计算公式、JOIN 条件与编译 SQL | 可在业务模式与**技术模式**之间切换（依据当前结果是否携带 SQL 开放），点击关联字段可查看 JOIN 条件，底部可展开折叠编译 SQL |

- 脱敏分组字段在图中单独标明脱敏标记，避免误解聚合粒度。
- `frontend/src/lib/lineageAccess.ts` 与服务端保持一致的权限判定逻辑，敏感字段不在前端兜底拼接。

---

## 4. 前端三层口径溯源交互

问数研报（`ResearchArtifactPane.tsx`）与自助分析（`AnalysisResult.tsx`）共用三层渐进式口径溯源组件 [CaliberLineageView.tsx](../../frontend/src/components/CaliberLineageView.tsx)：

1. **第一层（口径与边界摘要）**：展示命中的指标口径版本、时间解析区间、生效行级权限与脱敏提示。
2. **第二层（交互式字段血缘图 `FieldGraph.tsx` + `GraphRelations.tsx`）**：
   - 默认从左向右绘制业务字段、取数规则、指标与派生列；选择任意节点后查看完整说明并双向高亮相关路径，下方联动与 [影响分析](impact.md) 共用的「上游来源」和「下游影响」列表。
   - 再次点击或点「清除选择」恢复全图；支持全屏查看（`Esc` 退出）；窄屏自动支持横向滚动或切换为无障碍明细表。
   - 分步归因研报一次只渲染当前选中的单个步骤，支持按步骤切换核对。
3. **第三层（技术链路与编译 SQL）**：按权限展示分步执行明细与可折叠的参数化编译 SQL。

---

## 5. 相关模块与回归验证

- **后端**：`backend/bi-engine`（`LineageBuilder`、`Lineage`）、`backend/bi-domain`（`CalcSql`、`SpecCompiler`）、`backend/bi-app`（`QueryController` 响应脱敏）。
- **前端**：`frontend/src/components/CaliberLineageView.tsx`、`FieldGraph.tsx`、`GraphRelations.tsx`、`frontend/src/lib/fieldGraph.ts`、`lineage.ts`、`lineageAccess.ts`。
- **回归命令**：
  - 后端：`LineageTraceTest`、`CalcSqlTest`、`QueryApiTest`、`ApiContractTest`
  - 前端：`fieldGraph.test.ts`、`npm run check`
  - E2E（在 `e2e/` 下执行）：`npm run e2e -- -- --tags @field-lineage`（覆盖普通分析师问数、有 SQL 权限用户自助分析、自动归因报告的路径选择、全屏、`Esc` 退出、明细表、权限剥离与分步展开）。
