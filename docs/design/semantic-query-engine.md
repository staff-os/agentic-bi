# 语义查询引擎实现原理（SemQ / `bi-engine`）

## 同一记录的两个度量如何比较

普通 `filters` 叶节点可使用 `lt_field`、`lte_field`、`gt_field`、`gte_field`、`eq_field`、`ne_field`。例如 `{"field":"actual","op":"lt_field","value":"planned"}` 表示逐行核对实际量是否小于计划量。右侧是当前数据集的语义字段键；比较常量仍用原有 `lt` 等操作符。只允许在记录筛选中使用，不能放进 `having`。旧版解析器拒绝未知操作符，需要所有执行节点升级后再使用。

[FieldComparison](../../backend/bi-engine/src/main/java/io/staffos/query/compile/FieldComparison.java) 要求明确限定单表，两端为当前用户可访问的不同主表直接度量。只有存在未附加过滤的可加 SUM 口径、单位明确且一致、时间字段与主时间一致时才能编译。计算列、受保护列、分段表以及全部记录查询不开放。服务端从已绑定的字段生成列引用和固定比较符，任何一端缺失都停止。原有行级权限和时间筛选继续生效。任一端为空时不计入比较命中，两端都进入过滤血缘。查询指纹包含比较方向和双方引用。

这类条件先筛选记录，再执行计数或汇总。两组总和之间的比较是另一种计算。不能把记录比较改成汇总门槛，不能去掉条件转告警或分析台。

本文阐述**语义查询协议（`semq/v1`）**及其确定性编译、权限下推、多方言生成、SQL 网关、直连池与结果缓存的底层实现原理。核心代码位于 `backend/bi-core`（`io.staffos.semantic.*`）与 `backend/bi-engine`（`io.staffos.query.*`、`io.staffos.dialect`、`io.staffos.datasource.*`）。

---

## 1. 核心设计思想

1. **协议与物理 SQL 解耦**：所有查询入口（对话问数、自助分析、看板组件、告警、周报、MCP 工具）统一提交 JSON 结构的 `SemanticQuery`（`semq/v1`），引擎负责将其确定性编译为带绑定参数的目标数据库 SQL。
2. **绝不产生多表行放大**：跨数据集或跨周期的多指标查询不直接 `JOIN` 事实表，而是按 `(dataset, timeField, additivity, period)` 切分为独立聚合分支（`Branch`），分支内使用条件聚合（`CASE WHEN ...`）保留各指标口径过滤，再通过 **Drill-Across**（`UNION ALL` + 按维度元组二次归并）合并，从根源上杜绝扇出（Fan-trap）与重复计数。
3. **编译期强制安全与租户隔离**：无论上游传入何种模型快照，`SemanticCompiler` 入口第一步即执行 `source.forTenant(scope.tenant())`；行列权限、脱敏规则与导出密级均在编译与执行边界强校验。
4. **比率与非可加合计重算**：合计行（`rollup`）不直接对明细结果求和，而是基于原始行重新聚合计算，确保转化率、客单价与 `COUNT DISTINCT` 的合计值与同环比准确无误。

---

## 2. `semq/v1` 查询协议规范

协议定义位于 [SemanticQuery.java](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQuery.java)，由 [QueryParser.java](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/QueryParser.java) 负责反序列化与严格校验（同时兼容历史已保存看板中的旧协议名 `sq/1`，读取时自动映射为 `semq/v1`）。

| 字段 | 类型 | 语义说明 |
| --- | --- | --- |
| `version` | `String` | 固定为 `semq/v1`（兼容读取旧值 `sq/1`） |
| `dataset` | `String?` | 可选数据集键；省略时由绑定指标自动推导；单表明细查询时显式指定 |
| `metrics` | `MetricRef[]` | 指标列表，每项包含 `metric`（键/名称/同义词）、可选 `caliber`（如 `pay_cvr@v2`）与 `alias` |
| `derived` | `Derived[]` | 查询内派生计算，支持 `share(m)`、`daily(m)`、`vs_average(m)`、`rank_top(m)`、`rank_bottom(m)`、`falls(m, n)`、`rises(m, n)`、`delta(m)`、`ratio(a, b)` 及算术表达式 |
| `dimensions` | `DimensionRef[]` | 分组维度列表，支持 `level` 指定层级内更细粒度维度（如 `area` 下的 `province`） |
| `filters` | `FilterNode?` | 递归布尔条件树（`AND` / `OR` / `NOT` 与叶节点比较条件），作用于维度与字段 |
| `having` | `FilterNode?` | 聚合后过滤条件树，可引用指标列与同环比变化列 |
| `time` | `TimeSpec?` | 时间字段、时间粒度（`day`/`week`/`month`/`quarter`/`year`）、时间范围（相对/绝对/节假日 `days`）及对比方式（`dod`/`wow`/`mom`/`yoy`/`pop`/`last_year`） |
| `order_by` | `OrderBy[]` | 排序键，支持维度、指标、别名、派生列及对比变化列 |
| `limit` | `Integer?` | 行数上限，受租户 `QueryLimits`（默认与最大值）约束，超限抛出 `RESULT_TOO_LARGE` |
| `options` | `Options?` | `rollup`（`none`/`total`/`detail`，明细行必须显式声明 `detail`）、空值填充、缓存开关与超时设置 |

---

## 3. 确定性编译流水线（`SemanticCompiler`）

```mermaid
flowchart LR
    Q["SemanticQuery (semq/v1)"] --> T["1. 租户视图过滤<br/>forTenant(scope.tenant)"]
    T --> B["2. 语义绑定与口径解析<br/>Binder / MetricBinding / CaliberResolver"]
    B --> P["3. 权限覆盖与脱敏校验<br/>PermissionEngine / RowFilter"]
    P --> TR["4. 时间与节假日解析<br/>TimeResolver / HolidayCalendar"]
    TR --> CT["5. 口径切换提示与分段底表<br/>CaliberTimeline"]
    CT --> BR["6. 分支切分与 Drill-Across<br/>Branch + 条件聚合 + UNION ALL"]
    BR --> DR["7. 派生计算、同环比、HAVING、合计与排序<br/>ExpressionCompiler / Calculation / ResultClauses"]
    DR --> DL["8. 方言适配与 SQL 生成<br/>QueryDialect (7 方言)"]
    DL --> LN["9. 编译期血缘构建<br/>LineageBuilder"]
    LN --> CQ["CompiledQuery (SQL + Params + Lineage + Hash)"]
```

### 3.1 名称绑定与口径解析（`Binder`、`MetricBinding`、`CaliberResolver`）

- 支持按指标/维度键、中文名称及同义词绑定；无法唯一匹配时直接拒绝编译。
- **口径优先级**：查询显式指定 `caliber`（如 `gmv@v2`） > 用户个人口径偏好 > 指标当前默认口径。
- **复合指标展开**：复合指标在编译期自动展开为所依赖的原子指标列（内部计算列不暴露给最终输出），结果列按表达式合成，除法自动包裹 `NULLIF(..., 0)` 防止除零。

### 3.2 口径切换提示与分段底表（`CaliberTimeline`）

- 查询日期（含对比期）跨过口径切换日时，编译 `warnings` 说明涉及哪些口径，以及本次统一按哪个口径计算。生效日期只用于提示，不改变取数。
- 数据集可以配置按业务日期切换的底表（`TableFamily` / `TimePartitionBinding`）。只命中一段时直接读那张表；跨段时用 `UNION ALL` 合并，每段只取所需列并用绑定参数限制日期。查询日期没有对应底表时拒绝查询，不返回偏小的结果。规则见[数据集建模 §5.9](dataset-modeling.md#59-按日期切换底表)。

- **底表与维表默认过滤下推（`BaseTables`）**：数据集主表可声明 `baseFilters`、关联维表可声明 `Join.filters`（结构化 `FieldFilter`，禁止自由 SQL 字符串）。编译期将过滤条件自动下推至 `JOIN` 之前的单表子查询 `WHERE` 中（分段底表下推至每个 `UNION ALL` 分支内部），由所有指标与预览自动继承，并写入字段血缘（`DATASET_FILTER`）。建模保存的取值都是文本，绑定前按字段类型转成数值或布尔值；无法转换的内容原样交给数据库报错。未配置时生成的 SQL 与原路径完全一致。

### 3.3 权限下推与脱敏（`PermissionEngine`、`RowFilterSql`）

- 检查调用者对所涉全部数据集、指标与维度的可见性，校验业务域与密级。
- 将用户、所属用户组及未过期临时授权（`TimedMembership`）命中的行级策略编译为参数化 SQL 谓词（支持等值、排除条件与限制性 `AND` 规则，空值按不可见处理），下推至对应数据集分支的 `WHERE` 子句。
- 对超过用户密级但允许脱敏查看的维度列，按 `MaskPattern` 包装脱敏表达式；脱敏维度禁止排成交叉表列维度。

### 3.4 时间解析与节假日对齐（`TimeResolver`、`HolidayCalendar`）

- 统一解析相对时间（`last_week`、`last_n_days`、`last_n_weeks`、`mtd`、`ytd` 等）、具体日期区间及节假日区间。
- **对比期规则**：`dod`（日环比）、`wow`（周环比）、`mom`（月环比）、`yoy`（同比）含义严格固定；滚动周期（如近 N 天、近 N 周）的默认环比为 **`pop`（上一个等长周期）**，避免传统平移 1 天导致区间重叠。
- **节假日日历**：按租户导入年度法定节假日与调休日历；问及节假日但缺少年份日历时，必须触发澄清，不得推测日期；节假日同比按同一节日对齐（`last_year`）。

### 3.5 分支聚合、Drill-Across 与明细路径

- **聚合路径**：将参与计算的指标按 `(dataset, timeField, lastValue/非可加标记, period)` 归入不同 `Branch`。每个 `Branch` 独立连接其维表并附带行权限与时间过滤，内部用条件聚合计算各自口径，最后按输出维度元组进行 `UNION ALL` + 外层汇总（Drill-Across）。
- **明细路径（`DetailQueries`）**：当 `options.rollup == "detail"` 时走单表/关联维表明细编译，同样严格施加行级权限、密级脱敏与行数上限。
- **派生计算与窗口**：`Calculation` 与 `CalculationChanges` 处理占比、日均、较均值、前/后 N%、连续升降（`falls`/`rises`）、变化量（`delta`）与两指标比率（`ratio`），带对比时自动附加变化率或百分点变化列。

- **精细化半累加窗口（`NonAdditiveSql`）与漏斗转化指标（`ConversionCompiler`）**：
  - 当 `MetricCaliber` 声明 `NonAdditiveSpec(dimension, MAX|MIN, windowGroupings)` 时，编译器按 `windowGroupings` 分区并按非可加维度生成 `DENSE_RANK() OVER (PARTITION BY ... ORDER BY ... DESC/ASC) = 1` 窗口去重子查询后再聚合，支持按仓库+商品分别取最新/最早快照汇总；未声明时保持原有 `LAST_VALUE` 编译路径不变。
  - 当 `MetricCaliber` 声明 `ConversionSpec`（同数据源、`DIMENSION` 或已发布本体 `ENTITY` 关联、`RATE`/`COUNT`、`WINDOW`/`OFFSET` 窗口）时，`ConversionCompiler` 生成双 CTE（`bi_base` + `bi_conv`）分别下推时间范围、数据集默认过滤与行级权限，再按时间窗口做去重转化计算，避免笛卡尔积放大。
  - 口径复制、对话沉淀和比率拆解都保留窗口。口径编辑页只展示窗口，保存时原样带回，配置须通过接口或语义包。临时派生口径（平均、子集、逐行计价）不支持窗口，直接拒绝查询。
  - 转化定义同样随口径复制和表单保存原样带回，编辑页只展示。转化口径没有自己的聚合，不能用于临时派生口径，也不能附加过滤条件。

### 3.6 多数据库方言适配（`DialectId` & `QueryDialect`）

- `DialectId` 是唯一的方言名称与别名解析入口，未知方言名在编译前直接拒绝，绝不隐式回退 H2。
- `QueryDialect` 抽象基类配合 7 个独立方言类（`H2QueryDialect`、`PostgresQueryDialect`、`MySqlQueryDialect`、`StarRocksQueryDialect`、`SqlServerQueryDialect`、`OracleQueryDialect`、`ClickHouseQueryDialect`）分别处理周一分桶、日期字面量/参数、整数除法扩宽、`COUNT_BIG`、空值语义与分页语法（如 SQL Server 缺排序时自动补 `ORDER BY (SELECT NULL)` 再写 `OFFSET / FETCH`）。详见 [SQL 方言与 JDBC 适配](dialect-refactoring.md)。

### 3.7 编译期字段血缘（`LineageBuilder`）

- 在编译绑定完成后同步构建 `Lineage`：包含本次实际使用的指标口径、解析日期范围、权限边界、每个字段的来源（主表/关联表/计算字段直接输入 `DatasetField.inputs`）、参与的操作类型（`SUM`/`COUNT`/`FILTER`/`GROUP_BY` 等）以及派生列（`DERIVED`）依赖。
- 面向无 SQL 查看权限的用户时，服务端在返回前剥离物理表名、列名、技术公式、JOIN 条件和绑定参数。详见 [字段血缘图](field-lineage.md)。

---

## 4. 只读 SQL 网关与直连数据源管理

### 4.1 `SqlGateway` 与 `GatewayDialects`

- 用于受控探索与只读 SQL 校验场景，采用 **Apache Calcite** 解析 AST，严格执行：
  1. 仅允许单条只读 `SELECT` 语句；
  2. 校验引用的全部表列均在当前用户可见且已授权的数据集范围内；
  3. 自动注入租户与行级权限过滤；
  4. 禁用危险表函数、文件读取函数、Oracle 程序包/URI 函数、SQL Server 缺排序 `FETCH` 与 `WITH` 越权写法；
  5. 通过 `SqlText` 按目标方言正确转义文本常量与反斜杠后经 `GatewayDialects` 写出。

### 4.2 数据源连接池与协议适配（`DataSourceService`、`JdbcAdapter`、`PoolRetirer`）

- **凭据安全**：连接密码经 `SecretCipher` 加密存储，且仅允许发往原主机、端口与用户名，修改连接目标后禁止复用旧密码。
- **连接池生命周期**：所有取数、元数据同步、值域画像与预览统一通过 `DataSourceService.pool(...)` 获取连接池；配置变更替换下来的旧连接池统一移交 `PoolRetirer` 延迟安全关闭，严禁业务代码直接 `close()`。
- **协议策略**：`JdbcAdapter.of(type)` 按协议组合 URL 构造、连接白名单参数（如 MySQL 禁本地文件与多语句、ClickHouse 固定只读、Oracle 设置 `CURRENT_SCHEMA`）、会话检查与目录读取（`DriverCatalog` / `SystemCatalog`）。

---

## 5. 执行、缓存与结果暂存（`QueryService`）

1. **规范化缓存键**：`QueryService` 将编译后的规范化 SQL、绑定参数、权限指纹（包含租户数据集权限版本）、语义模型修订号与数据版本（`DataVersions`）组合哈希，命中 `ResultCache` 时直接返回。
2. **结果暂存与所有权校验（`ResultStore`）**：每次查询结果登记 `resultId` 用于分页预览与 CSV/Excel 导出。缓存命中时调用 `ResultStore.share(...)` 为当前调用者登记独立访问权，**绝不放宽 `ResultStore.get(...)` 的所有者校验**。
3. **预览与看板整页**：
   - 问数默认返回 `previewRows` 预览行，完整结果留存 `ResultStore` 供导出；
   - 看板组件调用 `QueryService.page(...)` 按组件上限取整页数据，并以 `limit + 1` 探测是否存在更多行（多出的一行不进入结果、下载和缓存）。
4. **可观测性**：`QueryService.cached(...)` 中的 Micrometer `bi.query` 只计量进入 `run(...)` 的执行段，不含编译、缓存命中返回和绕开该方法的执行路径。现已按入口另计 `bi.query.request`，以 `bi.query.cache` 区分命中、未命中和绕过，以 `bi.query.stage` 观察编译、连接与执行等阶段。只使用固定分类，指标不含数据源、数据集与查询指纹。详见[运行诊断](observability-p0.md)。

---

临时均值、条件子集与全部记录的状态计数见[临时计算口径](temporary-calculations.md)。

## 6. 核心回归验证清单

- 编译与方言：`CompilerSnapshotTest`、`DialectContractTest`、`DialectTest`、`TimestampFieldTest`、`CaliberTimelineTest`
- 协议与计算：`CalculationsTest`、`ConditionsTest`、`RatioTest`、`ChangeRankTest`、`TimeResolverTest`、`HolidayCalendarTest`
- 权限与网关：`DatasetPolicyTest`、`RowRuleComparisonTest`、`ExportAccessApiTest`、`SqlGatewayTest`、`GatewayDialectsTest`、`TenantIsolationTest`
- 连接与缓存：`DataSourceServiceTest`、`ConnectionPoolsTest`、`JdbcAdapterTest`、`SharedResultsTest`、`LineageTraceTest`
