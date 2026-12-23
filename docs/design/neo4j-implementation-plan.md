# 智析 BI 的 Neo4j 实施方案

> 设计提案，基于仓库 `83a31fc`。新增接口、类、开关和指标均为建议。当前运行方式见[第三阶段配置与使用](intelligence.md)。
>
> 前三个迭代的落地范围、部署、验证和与提案的差异见[发布前影响分析](impact.md)。问数先判断能否一起查已实现规则引擎部分，默认影子运行，见[图谱辅助问数](graph-assist.md)。它使用进程内目录图和独立开关 `BI_GRAPH_ASSIST`，不经过 Neo4j。归因按事件和指标构成补全计划也已实现，默认影子运行，见[图谱辅助归因](graph-attribution.md)。向模型提供图上下文仍为规划。

## 1. 首次验收要回答的问题

数据管理员准备修改“是否测试账号”字段。评审人想知道哪些指标会改变、哪些订阅要复核、为什么。先用[交易演示模型](../../backend/bi-core/src/main/resources/semantic-demo/trade.yaml)验证这个问题，再决定扩大图谱覆盖面。

| 演示模型中的真实引用 | 评审页应给出的解释 |
| --- | --- |
| `ds_trade.is_test_account` | GMV、订单数、支付转化率、退款金额的默认口径都用它过滤测试账号 |
| `pay_cvr@v1` 和 `pay_cvr@v2` | 两版都处于 active 状态，只有 v2 用这个过滤字段。固定 v1 的图表不会因这条过滤规则受到影响 |
| `vq_channel_gmv_last_week` | “上周各渠道的GMV”使用默认 GMV，应该进入复核候选 |
| `ds_inventory` | 期末库存和 GMV 都支持大区，但库存不依赖这个交易字段，应排除 |

在隔离测试库另建一张使用默认 GMV 的已发布看板、一个订阅、一条告警、一份经营周报和一张固定转化率 v1 的图表。评审页应能展开“是否测试账号 → GMV v2 的过滤条件 → GMV → 看板图表 → 看板 → 订阅”。同一订阅有多条路径时只计一次，保留每条原因。结果要区分“定义有依赖”“试编译失败”“回放数值变化”。图上存在路径只能证明第一项。

**立项标准**。用同一批资产比较现有查询、Java 本地遍历和 Neo4j。若主要需求仍是查一层同源指标，继续使用本地实现。以多种资产之间的路径、版本追溯以及实测查询成本决定是否扩大部署。

## 2. 现有代码能复用什么

| 入口 | 当前行为 | 改动位置 |
| --- | --- | --- |
| [CatalogGraph](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/CatalogGraph.java) 和 [GraphIndex](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/GraphIndex.java) | 按可见目录建图，写入 `BiTerm` 和 `BI_LINK`。先算本地邻域，再按需同步并核对远端结果 | 保留旧接口和本地实现。新图按版本异步构建，线上按需核对返回路径，完整双算移到测试和抽样比对 |
| [Discovery](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/Discovery.java) 和 [RoutedParser](../../backend/bi-app/src/main/java/io/staffos/app/config/RoutedParser.java) | 维度或数据集命中后取一个根节点的一跳关系加分。缺指标时最多推荐四项 | 支持多条件交集和兼容性解释，保留同名维度澄清和用户已确认的选择 |
| [MetricQueries](../../backend/bi-domain/src/main/java/io/staffos/metrics/MetricQueries.java) 与 `DependentAssetProvider` | 已有口径字段、原子指标到复合指标及看板、分析、告警、订阅的引用清单 | 复用作基准。新增按资产枚举的读取接口，保留图表、版本及中间依赖 |
| [ModelingService](../../backend/bi-domain/src/main/java/io/staffos/modeling/ModelingService.java) 和 `MetricService` | 已有发布校验、口径回放、审批和回滚 | 评审阶段增加影响预览，继续由现有服务执行校验、通知和发布 |
| [QueryService](../../backend/bi-engine/src/main/java/io/staffos/query/QueryService.java) 和 [SemanticCompiler](../../backend/bi-engine/src/main/java/io/staffos/query/compile/SemanticCompiler.java) | 可以针对指定模型只编译；已有字段权限、粒度检查、分数据集聚合和血缘 | 用 `compile(query, model, scope)` 验证候选。只有用户授权的回放才执行取数 |

架构延续 Spring Boot 模块化单体。元数据库和语义模型提供事实，Neo4j 保存可重建的引用关系，向量检索提供相似候选。图查询只接收服务端定义的操作和参数。业务 SQL、权限和最终计算继续走现有引擎。

## 3. 图模型与代码分工

### 关系按“使用方指向被使用方”存储

| 来源 | 关系 | 用途 |
| --- | --- | --- |
| 语义快照 | `Metric -DEFAULT_CALIBER→ Caliber`，`Caliber -DEPENDS_ON→ Metric` | 默认口径与复合指标输入。按版本解析表达式，保留原有复合指标限制 |
| 指标定义 | `Caliber -READS_FIELD→ Field -IN_DATASET→ Dataset` | 边属性 role 区分聚合、分子、分母、过滤、时间。字段键包含数据集 |
| 建模定义 | `Field -DERIVED_FROM→ Field`，`Field -MAPS_TO→ Dimension`，`Dimension -PARENT→ Dimension` | 复用计算字段解析结果。无法解析的 SQL 视图标记血缘不完整，不根据列名猜测 |
| 语义查询 | `Widget / Analysis / VerifiedQuery / Alert / Schedule -USES_METRIC→ Metric` 或 `-PINS_CALIBER→ Caliber` | 默认和显式版本分别连边。个人口径在请求时解析，无法判断时列为待确认 |
| 资产结构 | `Subscription -SUBSCRIBES_TO→ Dashboard -HAS_WIDGET→ Widget` | 看板草稿和发布版分开，订阅只沿发布版传播。周报从 `ReportSchedule.variables` 读取指标与维度 |
| 维度使用 | `Widget / Analysis / VerifiedQuery / Schedule -USES_DIMENSION→ Dimension` | 记录分组、筛选等用途并绑定实际数据集。不能把“支持此维度”当作“实际引用此维度” |

首期只处理语义字段、指标口径和结构化资产引用。物理库表列、运行血缘和事件后置。资产使用稳定 ID，图表键包含看板 ID 和版本。按 key、名称、别名解析历史引用，多个匹配记录为未解析。禁止凭名称跨域合并。仅保存不透明标识、版本、关系及必要枚举，展示名称从授权服务读取。禁止写入业务行、SQL、问题原文、收件人、用户属性、模型密钥或行权限谓词。

### 建议新增的模块内接口

| 模块 | 新增内容 | 具体职责 |
| --- | --- | --- |
| `bi-core` | `GraphRef`、`DependencyEdge`、`AssetDependencySource` | 定义标识、来源版本、关系角色和租户内批量读取协议，保持纯 Java |
| `bi-domain` | 各资产的 `AssetDependencySource` 实现 | 按租户批量读取结构化查询。不能逐指标调用 `usesOf` 反复扫全库，也不能将草稿和发布版合并 |
| `bi-app` | `GraphProjector`、`GraphSyncJob`、`GraphReader`、`ImpactService` | 组装快照与周报，提供本地和 Neo4j 两种读取实现，执行路径授权、去重及版本核对 |
| `bi-engine` | 复用 `PermissionEngine`、`QueryService` 和 `LineageBuilder` | 领域层不依赖 Neo4j。候选模型和正式模型分别编译，保留结构化失败原因 |
| `bi-agent` | 可选 `QueryContextProvider` | 由 `bi-app` 注入已授权上下文，规则模式不调用外部模型，模型继续只生成 `sq/1` |

### 一条可验证的查询模板

新标签和旧 `BiTerm` 共存。`ns` 由服务端按租户、图版本、投影类型和构建批次生成。`id` 是包含类型的稳定内部标识。下例只查字段影响的默认指标及其已发布看板订阅，其他路径分别编写模板。

```cypher
CREATE CONSTRAINT bi_ref_key IF NOT EXISTS
FOR (n:BiRef) REQUIRE (n.ns, n.id) IS UNIQUE
```

```cypher
MATCH p = (f:BiRef {ns: $ns, id: $fieldId})<-[r:READS_FIELD]-(c:BiRef)
          <-[:DEFAULT_CALIBER]-(m:BiRef)<-[:USES_METRIC]-(w:BiRef)
          <-[:HAS_WIDGET]-(d:BiRef)<-[:SUBSCRIBES_TO]-(s:BiRef)
WHERE all(n IN nodes(p) WHERE n.ns = $ns)
  AND d.stage = 'PUBLISHED'
RETURN DISTINCT s.id AS subscription, d.id AS dashboard, w.id AS widget,
                m.id AS metric, c.id AS caliber, r.role AS reason
ORDER BY subscription, dashboard, widget, metric, caliber, reason
LIMIT $fetchLimit
```

显式口径用 `PINS_CALIBER` 直接连到版本，默认版本切换不沿固定版本传播。改字段时两条路径都查。变更维度时再核对数据集绑定。对高扇出查询限制时间和行数，按稳定键续查，超限返回“结果不完整”。对外分页、计数均在鉴权后执行。避免全图无方向遍历。语法参考 [Neo4j 唯一性约束](https://neo4j.com/docs/cypher-manual/current/schema/constraints/create-constraints/) 和 [Query API](https://neo4j.com/docs/query-api/current/query/)。部署迁移账号创建约束，应用复用现有参数化 HTTP 接口并校验响应体错误。

## 4. 同步、权限和故障处理

### 先按快照重建，规模上来后再增量更新

1. **确认归属**。[SharedSemantics](../../backend/bi-app/src/main/java/io/staffos/app/store/SharedSemantics.java) 使用 `semantic_snapshot.id=1` 广播共享快照。不能把整个快照复制给每个租户。用已发布建模记录、指标记录和明确标注为共享的基础模型确定归属。缺失归属的对象不建租户图，保留原可见目录方案。先在单个演示租户跑通，双租户测试通过后才扩大范围。
2. **捕获一致版本**。在 `SharedSemantics` 暴露同一次读取的版本和不可变模型。启动回放完成后首次构建。全局 revision 用来发现变更，按租户计算与图有关的内容摘要，忽略命中次数等无关变化。单独维护资产修订号，覆盖看板发布、删除、分析保存、告警、订阅与周报调整。在资产持久化的同一事务递增，未覆盖的来源按批次扫描对账并标明最后核验时间。
3. **后台构建**。通过 Flyway 增加 `bi_graph_build`，记录租户、语义摘要、资产版本、图结构版本、批次、状态、计数、租约和失败信息。多实例通过数据库条件更新抢占任务。新批次在独立命名空间按批 `UNWIND` 和 `MERGE`。失败重试幂等，边的唯一标识包含角色，避免分子、分母等关系互相覆盖。
4. **验证并切换**。校验节点、边、摘要和已知路径，再确认源版本未变，使用条件更新切换当前批次。任一步失败均不切换。保留上一成功批次供排查，延时清理失效批次。只有版本一致才可用于当前评审。多实例错序完成不能让旧版本覆盖新版。
5. **后续优化**。若全量构建无法达到新鲜度目标，再引入与业务写入同事务的事件表，按租户和对象版本消费。删除事件清理旧引用，定期全量核对。发布请求不等待图服务。

### 权限与降级

- 旧检索继续按实际可见目录分区。新增治理图由内部服务访问，按租户隔离。服务端解析根对象，逐节点、逐关系复核当前权限与实际绑定。指标复用 `SemanticSearch.queryable`，字段复用 `PermissionEngine`，资产按各自服务的访问规则过滤。路径含不可见中间节点就整条排除。先授权再排名、计数和生成解释，模型与 MCP 也遵守同一规则。
- 个人资产缓存必须包含用户 ID、租户、工作区、`PermissionEngine.fingerprint`、图批次和资产授权版本。当前 `Scope.permissionFingerprint()` 未包含用户 ID。首期不缓存个人资产结果。权限回收不等待重建。
- 新图慢、不可用、未建好或版本过期时，问数立即走本地。治理页回到已知的本地引用，若未覆盖全部资产，显示“仅展示已核验引用”，禁止显示“无影响”。提交发布时仍执行原有发布检查、乐观锁和权限校验。禁止用图查询失败放行变更。
- 为图请求单设超时和熔断。现有 `JsonPost` 的默认超时为 10 秒，建议问数图查询从 250 毫秒预算开始，评审查询从 2 秒开始，后续按实测调整。权限服务失败时拒绝不确定的访问。

## 5. 分阶段交付

### 第一阶段 · 发布前影响分析

在数据集发布检查、指标口径评审页加“影响范围”，支持按资产类型查看原因、跳转和试编译。首版只读，通知和复核状态沿用原审批流程。

| 拟新增接口 | 行为 |
| --- | --- |
| `POST /api/v1/semantic/impact/preview` | 输入对象类型、对象键、草稿版本；服务端读已存草稿，计算新旧差异，返回受影响资产、路径、来源版本、引擎、核验时间、完整性和降级原因 |
| `POST /api/v1/semantic/impact/validate` | 输入预览标识和已选资产 ID；绑定调用人和版本，重新鉴权。用正式和候选语义模型分别试编译，区分新增失败、原有失败和可编译但结果待复核 |
| `GET /api/v1/admin/graph/status` | 仅向获授权的管理员展示当前租户同步延迟、失败批次、未解析引用和降级次数 |

预览要同时检查旧图被移除的边和候选模型新增的引用。草稿在内存做差异计算，不进入发布图。候选模型由建模和指标模块提供只读构建入口。试编译不执行 SQL，不发送报告；只有具备等效运行权限时才判断订阅或周报能否正常运行，否则返回“需所有者复核”。对未绑定固定查询的动态周报先核对指标与维度，不宣称已验证全部执行步骤。

### 第二阶段 · 问数先判断能否一起查

1. `Discovery.rank` 同时提取多个已识别的指标、维度和数据集。先锁定明确选择，再从现有词典和向量结果各取候选，补充图上的已验证问句与依赖。保留业务域和数据集限定，同名维度按不同 ID 处理。
2. 先排除下线、越权、数据源冲突、维度不全和口径不兼容的组合。对候选 `sq/1` 做限量试编译。图只提供可选关系，编译器有最终决定权。排序先看明确匹配和已验证问句，再看全部条件覆盖程度、向量分数。问题仍有歧义时保留澄清。
3. 在 `RoutedParser` 和 `LlmQuestionParser` 间增加受控上下文。保留已验证问句优先、用户明确条件、追问选择和规则模式。只给模型提供有权限的指标、共同维度、口径摘要和有效样例。不得把图查询语言、任意 SQL 或不可见路径作为模型执行入口。
4. 保持现有 `/api/v1/semantic/discover` 和 `/api/v1/semantic/metrics/{key}/graph` 兼容，按需增加可选解释字段。新增查询建议可先在问数澄清卡片试用。

| 试问 | 预期结果 |
| --- | --- |
| “上周各渠道的GMV” | 优先复用现有已验证问句 |
| “按大区看 GMV 和期末库存” | 在用户有两个域权限的前提下，识别共同维度 `area`。交易和库存各自聚合后按共同维度合并，库存保留期末口径 |
| “按渠道看 GMV 和期末库存” | 说明库存缺少渠道，询问改为按大区看两项，或按渠道看 GMV、单独看库存。不得默默丢掉库存或渠道 |
| “按渠道看一下” | 给出有权限的候选及理由，用户选择后再查 |

### 第三阶段 · 故障定位、辅助建模与归因

- **数据延迟**。结合 `FreshnessService` 和 `MetricReadiness`，从延迟数据集追到受影响的指标、看板及待运行周报。沿用现有调度策略；先展示受影响清单，不自动停发。
- **建模建议**。从已发布模型复用同源、已验证的主表与维表关联。候选显示来源、基数、唯一性与匹配率。重新执行 `checkJoin`，由建模人员确认后发布。禁止用最短路径自动连接事实表，跨数据源继续分查。
- **运行血缘**。从 `Lineage.MetricTrace` 和 `FieldTrace` 提取实际使用的字段、版本和用途，按租户、资产版本和时间窗汇总。定义依赖与运行记录分开显示。缺少近期运行记录不能据此判定无影响。
- **归因辅助**。图上找相关指标和事件，由 `EventRecallTool` 校验时间、权限和筛选范围，再用现有分析工具验证变化。只将事件表述为待验证线索。先用离线样本衡量收益，再考虑增加只读 MCP 工具。

## 6. 研发拆分与上线门槛

以下为初步工作量估计，假设复用当前 HTTP 客户端、现有部署环境和审批页面。容量扩容、历史脏数据修复与跨数据源计算另估。

| 顺序 | 交付内容 | 参考人日 | 通过后再做什么 |
| --- | --- | ---: | --- |
| 1 | 固化演示样例，做本地依赖提取器，定义结果和授权契约 | 3–5 | 检查两个租户、两个口径版本、两种看板状态 |
| 2 | 异步建图、双实现、故障降级、后台比对 | 5–8 | 在隔离 Neo4j 上核对集合、路径和同步成本 |
| 3 | 影响预览、候选试编译、评审界面、回归 | 6–9 | 首期共 14–22 人日，选择试点租户只读上线 |
| 4 | 多条件检索、可查性校验、问数澄清和离线评测 | 6–10 | 收益达标才将图上下文接入默认模型路线 |
| 5 | 延迟追踪、建模建议、运行血缘、事件线索 | 分项评估 | 根据首期使用频次和误报记录选择下一项 |

### 验收清单

- **正确性**。建立人工标注的字段、口径、数据集、看板及订阅依赖清单。第 1 节样例四个默认指标全中，固定 v1 和库存零误报。另测复合指标、计算字段链、草稿覆盖发布版、删除、回滚、动态周报和无明确归属的资产。对无法解析的引用必须给出不完整标志。
- **隔离**。使用两个租户、同角色不同所有者、私有看板、禁用指标、列权限变更、临时授权到期场景，验证路径、名称、计数、排序、解释和模型上下文均无越权信息。抽样比较同一查询开关图服务前后的口径、行过滤、掩码与数值。
- **恢复**。模拟构建中断、重复消费、图返回缺边、旧批次延迟完成、Neo4j 离线。检验现有问数和发布校验可用，过期图不参与决策。对缺边采用构建清单校验、定期复核和抽样本地比对，发现差异后隔离故障批次并重建。
- **性能**。建议先用 1,000 个指标、10,000 个图表、含高扇出节点的合成目录，固定并发度、冷热缓存和变更比例。分别记录现有实现、优化后的本地实现、Neo4j 的 P50/P95、应用堆占用、构建耗时、图存储量和降级率。试点目标为影响预览首屏 P95 ≤ 1 秒，发布后 60 秒内图更新；上线前按实际规模校正。
- **问数**。冻结至少 100 道分层题，覆盖同名维度、明确指标、多轮追问、口径、无法组合及权限。相同模型、数据和权限下，比较现有检索与加入图关系后的前 3 个候选命中率、错误执行率、正确澄清率和响应耗时。建议以模糊题前 3 命中率提升 5 个百分点或以上、明确题准确率不降、权限违规为零作为扩大试点的条件。

### 交付与回退

1. 复用 `BI_NEO4J_URL`、`BI_NEO4J_USER` 和 `BI_NEO4J_PASSWORD`。拟增加 `BI_GRAPH_MODE=legacy|shadow|impact|assist`，默认 `legacy` 保持当前行为。新模式按租户启用。`shadow` 只在后台比对，`impact` 开启只读评审，`assist` 再开启问数增强。新图异常回退至本地，紧急停用外部图时清空 URL 并重启相应实例。
2. 对照 `bi-api-contract/openapi.json` 维护契约。界面改动前阅读根目录 `DESIGN.md` 和 `bi-web/AGENTS.md`，保留现有“指标关系图谱”区域、键盘交互和可读路径列表。同步更新设计、部署说明和运维手册。
3. 重点回归 `PhaseThreeApiTest`、`MetricApiTest`、`DatasetApiTest`、`DatasetPolicyTest`、`LineageTraceTest`、`AgentServiceTest` 和 `OperationsTest`。新增图读写契约、版本切换、故障注入和权限测试。后端执行 Maven 测试，前端执行 `npm run check` 与 `npm run build`。浏览器覆盖 `@phase-three`、`@metric-access`、`@operations`、`@file-breakdown`、`@plan-isolation` 和 `@weekly-confirm`。在隔离服务上设置 `E2E_BI_GRAPH=1`，另跑一次断开图服务的回归，邮件和模型用本地替身。
4. 首期评审以路径可解释、版本判断正确、故障可退为交付条件。若本地实现能以更低成本满足相同目标，保留统一接口，生产租户可继续选择本地后端。
