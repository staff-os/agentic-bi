# W8 详细设计 · 业务对象、历史关系与本体演进

[对话中的对象问数](unified-business-questions.md)可在原输入框核对单项指标的历史归属。新试点默认关闭，生效后手选表单移至「更多 → 高级查询」。下文中的对象问数弹窗仍适用于关闭模式和旧客户端。

[研究与实施顺序](w7-w8-design.md) · [W7 对账与证据](w7-answer-trust.md)。前两节说明实际能力，其后保留原设计。

[问数 P2](nlq-p2-delivery.md)扩展了受控的多事实共同分组、总量计算和多个历史分支。使用扩展前须按租户启用，单条关系的原接口仍可使用。

## W8.1 使用与实现范围

1. 租户管理员或数据管理员打开「数据集 → 业务对象 → 新建定义」。对象选已发布数据集并按顺序指定身份字段，可绑定属性和指标。事件还需发生时间与已发布主体，关系需选择同域同源的已发布端点、基数和键对。时间关系仅记录声明。对象与事件详情页提供「基础属性 / 扩展属性（经已发布关系可导航的关联对象属性）/ 关系图谱」三视图（`OntologyEntityGraph.tsx`）。
2. 保存草稿会检查绑定的有效性。校验定义再检查下游引用。提交审批后，作者和提交者均不能自审。另一名具备权限的管理员审批或退回。通过后仍须单独确认发布。新修订保存后，原发布版本继续生效。
3. 版本过期返回 409，刷新后重新校验。已发布依赖固定到具体版本，有引用时不允许单独覆盖被引用的版本。角色、密级、维度业务域和租户共同限制目录内容，关系端点不可见时隐藏关系。
4. 单独发布仅更新目录。只有通过发布包数据校验的路径可以执行受控关联。升级时先统一节点版本再发布。

### 已交付接口

以下为同步请求，统一前缀 `/api/v1/ontology`，详见 [OpenAPI](../api/openapi.json)。每份草稿对应一个发布包，沿用同一 id。请求不传租户和审批身份。

| 方法与路径 | 说明 |
| --- | --- |
| GET /catalog | 按当前权限返回 assets、drafts 和可选的 datasets。搜索和筛选在此范围内进行 |
| GET /assets/{id} | 默认返回当前生效定义，带 rev 时读取指定内容修订（含草稿）。按当前权限重新核对依赖，无权或不存在均返回 404 |
| POST /drafts | 传 definition，新建时 id 为空串、revision 为 0。服务端分配 ID 和修订 |
| PUT /drafts/{id} | 传 definition 和 expectedRev。保存新内容递增 definition.revision，类型与标识保持不变 |
| POST /bundles/{id}/validate、submit、review、publish | 路径末段分别替换成对应动作。每次传最新工作流 rev 作为 expectedRev，review 另传 approved 布尔值。重复使用旧版本会被拒绝 |

Flyway V50 建立版本、草稿和流转记录，V54 增加依赖、发布、校验、凭证和使用统计。读取旧快照时将缺失的定义集合视为空。

## W8.2–W8.4 操作指南

1. 在「业务对象 → 从元数据获取建模建议」选择数据集或已保存定义。推荐依据为当前可见的字段、粒度、已发布关联与既有画像数量。采用后进入草稿。原子求和公式走指标草稿，词义提案要求另填授权的正反例。不能借此直接发布。
2. 需要对齐不同事实或历史维度时，先声明一致的编码体系、业务时区、日历与币种。状态代码与终态只定义合法约束，不推断未记录的历史。按发生时间使用左闭右开区间，按观察时间须指定确切日期或时间戳。禁止一对多汇总、跨源、无法证明目标权限、历史空档或多重匹配。
3. 「发布包与效果跟踪」选择关联的修订。勾选更新引用时，包内引用会改为新版本。试编译只读取目录及影响，不扫描业务行。全量数据校验由租户管理员单独发起，可以选择已冻结的财务对账版本。未选控制表时只验证结构和数据完整性，不能据此宣称财务对账一致。校验后再次提交、由独立审批人通过并确认发布。内容、权限或批次变化后重新验证。校验和数据凭证有效期 24 小时，过期后可对已发布定义重建校验包。
4. 冻结来源支持版本化文件、外部快照、固定日期的演示库。只读历史表可由部署方在 `BI_IMMUTABLE_TABLES` 逐表登记 `租户/数据源键/物理表/批次`，逗号分隔。仅允许登记确实不会原地改写的快照表。数据源有变更通知时旧凭证失效。全量校验要求直接绑定单表列。应用不能替源库保证表只读。
5. 「问数 → 对象问数」按会话限定范围选择指标、可用维度和关联路径，核对条件再取数。取值与执行选项均为一次性，五分钟到期。多事实先独立汇总再按共同维度对齐，时间含义分别显示。自然语言定义解释默认观察，管理员启用后可问“什么是某对象”。关闭解释不撤销显式查询权限。
6. 发布效果按发布前后各 14 个完整业务日、权限分组和实际版本比较。每组不足 5 条隐藏。差评和独立复核分开，未复核不算正确，不能从同期变化推出因果。恢复旧版本只产生新草稿。

接口以 [OpenAPI](../api/openapi.json) 为准。单定义流转仍用原接口。多定义包通过 POST /ontology/bundles 建立，使用 /ontology/releases/{id}/validate 和 /decide。异步校验查询和取消通过 /ontology/validations/{id} 与 /cancel。效果查询使用 /ontology/releases/{id}/outcomes，独立复核使用 /ontology/sample-reviews。

## 1. 从业务问题确定边界

销售问“客户 C7 今年的回款算哪个区域”。系统应先区分“按回款发生时的归属”与“按客户当前归属重看历史”。两种都可用且问句未指定时请用户选择，不能默认最新。前者按每笔回款发生日找客户版本，后者按明确的观察日选一个客户版本。两种口径都执行当前用户权限。

| 问题 | 需要的定义 | 行为 |
| --- | --- | --- |
| 客户有几张订单 | 客户身份、订单主键、下单时间、有效订单条件 | 仅采用已批准的订单数指标。找不到订单粒度就澄清，不能把订单行当订单 |
| 订单与回款总额分别多少 | 两个事实粒度、共同客户维度、币种、各自时间角色 | 同源分支汇总。说明下单期与回款期；“本月订单截至今日回款”需要订单批次关联，不能替换成两张表各查本月 |
| 某笔回款对应哪个订单 | 回款到订单的直接关联或核销分摊关系 | 单一订单可按受权关系查询。涉及多单分摊且没有核销表时明确无法确定 |
| 3 月 15 日客户转区后回款计入哪里 | 客户区域历史、回款日期、有效期约定 | 按发生日计入新区域。没有可靠历史关系时不得套用当前区域 |
| 为什么转区后回款下降 | 数值证据、可见的业务事件 | 只给按口径计算的变化；转区是待核实线索，禁止由关系推断因果 |

首期交付只读业务目录和受控查询。业务行留在源库。对象类型定义“客户是什么”，实例指向一条受权业务记录。业务对象事件记录付款等事实的语义，与现有 [BusinessEvent](../../backend/bi-core/src/main/java/io/staffos/semantic/model/BusinessEvent.java) 中供归因参考的背景事件分开。不得把每笔交易复制进事件库、提示词、图谱或学习信号。

## 2. 类型、身份和版本

### 2.1 元模型

所有引用均绑定稳定标识及版本，禁止用显示名称和物理列名建立跨资产引用。模型中存语义字段键，物理映射经数据集发布和编译器解析。首期只允许本租户拥有新定义，可依赖明确允许的共享基础资产。

| 定义 | 必填字段 | 不变量 |
| --- | --- | --- |
| ObjectType | id、key、label、domain、rootDataset、identityFields、grain、properties、stewardRef | 身份键顺序固定、类型明确、非空、同一业务粒度唯一。跨系统编码必须声明命名空间 |
| PropertyBinding | id、datasetRef、fieldRef、semanticType、role、unit、visibility | 属性可见性取对象、数据集、字段、脱敏规则交集。金额附币种和单位，日期附时区和业务角色 |
| ObjectState | stateProperty、allowedCodes、terminalCodes、transitions | 不推测缺失的中间状态。只有现状表时仅展示当前状态，没有事件序列不能计算状态停留时长 |
| EventType | id、factDataset、eventKey、occurredAt、subjectBindings、metricRefs、grain | 一笔事件标识唯一。冲销、退款、作废须由已评审口径定义，时间和金额缺失不能默认为零 |
| RelationType | id、source、target、keyPairs、cardinality、optional、timeBinding、evidenceRef | 键类型与顺序兼容。对象可导航不代表可参与汇总。反向关系单独鉴权 |
| TimeBinding | mode、factTime、validFrom、validTo、zone、precision | STATIC、VERSION_KEY、AT_EVENT、AS_OF 四种模式，后两种必须声明时间来源；禁止自由 SQL |
| MetricBinding | metricRef、caliberRef、subject、event、timeRole、unit、additivity、allowedDimensions | 引用已发布指标，禁止在对象属性中藏第二套公式或行级规则 |
| GrainContract | factRef、rowIdentity、sharedDimensionRefs、keyNamespace、dateRole、calendar、currency | 标识一行的含义和可对齐的维度。相同名称、相同类型或样本全命中都不足以自动证明语义相同 |

**主键策略。** 对象类型使用全局不透明内部 ID，显示键在租户内唯一，校验唯一约束使用 (tenant,kind,key)。业务身份是 (租户,对象类型,身份命名空间,有类型的键元组)，不拼接字符串。组合键不丢前导零，不私自忽略大小写。历史客户表的自然键会重复，须绑定另一个唯一客户主表，或用经验证的版本标识区分客户与客户版本。客户显示名允许重复。

### 2.2 示例草稿

以下为一份关系草稿的逻辑内容。ID 为示例引用，服务端从已保存的草稿版本读取对象与字段。示例不用原始样本值。

```json
{
  "key": "payment_region_at_payment",
  "source": {"kind": "EVENT", "id": "ev-payment", "revision": 2},
  "target": {"kind": "OBJECT", "id": "obj-customer-version", "revision": 5},
  "keyPairs": [{"from": "customer_id", "to": "customer_id"}],
  "cardinality": "MANY_TO_ONE",
  "optional": false,
  "timeBinding": {
    "mode": "AT_EVENT",
    "factTime": "paid_on",
    "validFrom": "starts",
    "validTo": "ends",
    "zone": "Asia/Shanghai",
    "precision": "DATE"
  }
}
```

该关系要求同一客户在付款日恰好命中一个版本。复合租户键必须包含源表隔离所需的全部键；平台 tenant 过滤不能代替源表中的组织键。外键不足以证明两表授权等价。

### 2.3 持久化和语义快照

| 元数据库表 | 主键和内容 | 约束 |
| --- | --- | --- |
| ontology_asset | (tenant,id)，kind、key、head_rev、active_rev、status、lock_version | 租户内同类业务键唯一。已发布版本不允许原位修改 |
| ontology_revision | (tenant,id,rev)，parent_rev、base_catalog_rev、definition_json、schema_version、author、created_at | 只追加。引用版本不浮动；不含业务行、原问句或样本原值 |
| ontology_edge | (tenant,id,rev,role,ordinal)，target_kind、target_id、target_rev | 正反向按租户与目标版本建索引。基础共享资产引用经目录权限核验 |
| ontology_validation | (tenant,run_id)，bundle_ref、candidate_rev、catalog_rev、binding_refs、scope_ref、source_epoch、rule_version、state、summary、valid_until | 保存违规代号与分级计数，不存重复键原值。执行超时为无法确认 |
| ontology_release | (tenant,bundle_id,rev)，manifest、base_rev、validation_ref、submitted_by、reviewed_by、state、published_rev | 提交与审批分离；相同请求重放只返回同一发布结果 |
| ontology_outcome | (tenant,release_id,day,cohort,mode)，eligible、resolved、clarified、corrected、reviewed、wrong、unresolved | 只存去重汇总，禁止按明文问句分群。样本过小隐藏细分 |

- bi-core 增加不可变的定义集合，扩展 [SemanticModel.Owned](../../backend/bi-core/src/main/java/io/staffos/semantic/model/SemanticModel.java)、Builder、复制与 forTenant 投影、引用校验、加载器和旧快照恢复。顶层独立对象、关系和事件按内部 ID 归属，内嵌属性继承父归属。缺失归属的新类型一律不可见，不能沿用旧对象“无归属即可共享”的默认推断。
- [SharedSemantics.Snapshot](../../backend/bi-app/src/main/java/io/staffos/app/store/SharedSemantics.java) 增加可空集合；读旧版本转为空列表，旧版本不补造关系。同步核对 SemanticOwners、启动重载和各节点修订传播。先部署所有节点能读写新字段的版本，再开放发布，防止旧写者覆盖新集合。
- 草稿与校验结果留在元库。生效定义随整个语义快照发布，编译器只读同一个租户视图。请求绑定快照号，缓存键携带语义版本，涉及 AS_OF 还须包含解析后的绝对观察日。索引落后时回到本地同版本目录；禁止从 Neo4j 或向量索引补全不可见资产。
- 旧定义被引用时只能停用新建入口或创建替代提案。删除与变更必须检查已发布看板、指标、订阅、已验证问句和历史版本引用。历史回放缺版本时要求重新核对，禁止自动换成当前定义。

## 3. 从元数据生成建模建议

### 3.1 候选生产和人工采用

1. **收集证据。** 沿用 [AutoModeler](../../backend/bi-domain/src/main/java/io/staffos/modeling/AutoModeler.java)、RelationFinder、MetricIdeas、[脱敏画像与 SQL 规则](ontology-enrichment.md)。先用声明键、已发布同域关系和审批过的词义，再看命名、注释、统计量。字段样本、注释与导入 SQL 一律当数据，不能当作执行指令。
2. **生成结构化草案。** 候选包含 kind、目标草稿版本、建议字段、证据来源、未确认假设、反例和所需验证。只有语义键进入候选。模型只能在允许的候选里补业务描述，不能新增物理列、授权、公式运算符或连接条件。未配置模型时可产生规则建议。
3. **按风险分类。** 已声明键且全量核验通过可推荐；只有名称相似、样本全命中、时间角色不明、币种不明归待确认；已知重复、无效版本区间、跨租户或单位矛盾直接拒绝。不给缺乏校准依据的百分比置信度。
4. **分别落入治理入口。** 对象与关系到本体草稿。词义到已有概念提案。指标公式到指标草稿及口径评审，原 SQL 的全部过滤、关联、取数语义必须可等价改写。采纳不能修改已发布指标。未发布依赖阻止对象包生效。
5. **采用和发布均重验。** 采用只写草稿，提交时固定依赖，发布前核对证据版本。检测到数据结构、权限、父版本变化时重新评估，不能沿用之前的同意。

### 3.2 具体规则和成本

| 观察 | 可以建议 | 不能自动决定 |
| --- | --- | --- |
| payment_id 唯一且有 paid_on、amount | 回款事件、事件时间、金额字段 | 是否成功入账、退款符号、净额、含税与币种转换 |
| customer_id 同名跨表 | 客户关系候选及键类型检查 | 是否同一客户编码体系，缺组织键能否跨部门关联 |
| paid_amount 与 due_amount | 展示分子、分母候选及零分母问题 | 直接平均行级回款率或默认分母取订单总额 |
| starts、ends 和重复自然键 | 历史版本候选 | 自动套用当前记录、按最新一条去重或自动补日期 |
| 状态值中有取消、关闭 | 枚举释义草稿 | 推断合法状态迁移、自动排除取消订单 |

保留现有 [自动建模预算](auto-modeling.md) 的候选数、时间与抽样边界，不把样本核验升级为全量证明。敏感列（密级 ≥ 2 或 PII 命名）不得采样原值。禁止把原始行或低频身份值发给外部模型。昂贵的全量校验由获授权的管理员单独发起，有并发、超时、取消和审计；超预算保留草稿并标待核实。

## 4. 查询如何落到 SemQ

### 4.1 对象选择与权限

1. 从 `SemanticRepository.current(scope)` 获取可见目录。限定数据集时所有候选都在限定范围，逐个验证域、数据集、指标、属性和关系端点。关系不允许用户继承目标的数据访问权。不可见目标不显示名称、数量或“还存在其他结果”。
2. 先识别对象类型，再用 `QueryService.values` 按当前权限查允许的维度取值。重名、多个时间角色、多个可用路径、值域不完整均澄清。候选只有同名显示值且没有可见区分字段时，要求补充已授权标识，否则停止。受限原键不得传给客户端。
3. 首版最多走一条已批准的关系边。多跳浏览按每步重新授权。选项用短时不透明引用绑定租户、用户、会话、修订和所选路径，不能在其他会话使用。失效后重新选择。仅咨询业务定义时走 dialogue，不执行取数。
4. 将关系、日期角色和属性绑定到已发布的数据集、维度和口径，仍生成 `semq/v1`。计划保存所选关系版本，编译时再验证。不能完整表达时返回缺失项。不得把 LLM 产出的任意路径、SQL 或过滤片段交给引擎。
5. 需要读取目标对象时，目标行策略与源行策略都必须能由同一受权计划执行。首版只允许已建模、权限已表达完整的关联。仅检查端点可见性不足以证明逐行可读。不能证明时停止，不向用户报告缺失的受限行数。

### 4.2 可加事实和共同粒度

**编译前校验。** 两个事实必须同源，且每个请求维度、时间角色、币种、单位与过滤条件都有可验证的各分支映射。对象键命名空间必须一致，比较编码而非标签。筛选只适用于其中一张事实表时，明确要求用户选择分开查看；不能悄悄丢掉条件。不同来源仍走现有跨源拒绝路径。

**计算。** 沿用 [SemanticCompiler](../../backend/bi-engine/src/main/java/io/staffos/query/compile/SemanticCompiler.java) 的分支聚合、UNION ALL 和维度对齐。明细粒度禁止事实直连。无事实的分支保留缺失语义，无依据不得补零；按既有口径处理显式补零。去重指标按目标粒度重算，期末库存按期末取值，比例从汇总后的分子和分母重新计算。阶段一不支持无法证明正确的跨事实临时公式。

**示例。** 两笔订单、三笔回款，按客户汇总得到订单 300、回款 220。没有订单发生时的区域明细时，不能把 300 元按回款时归属复制到华东和华南，也不能把 220/300 宣称为该月新订单回款率。需要确认订单批次、退款、币种及回款归属后才允许发布这种指标。

### 4.3 历史归属

优先使用事实表上已有的维度版本键做等值关联，并验证版本键唯一、非空和覆盖。其次评估有效期区间。明细一对多只允许导航，不进入指标汇总。多对多分摊和任意递归不在首版。

| 模式 | 绑定 | 拒绝条件 |
| --- | --- | --- |
| STATIC | 唯一目标键 | 同键多条、键缺失或存在未经声明的历史行 |
| VERSION_KEY | 事实上的历史版本键 | 版本不存在、重复、业务键不一致或与已声明的发生时间冲突 |
| AT_EVENT | 事实发生时间 t | 未指定业务时间字段、区间不完整、时间精度有歧义 |
| AS_OF | 用户确认的绝对观察时点 t | 缺少观察时点、历史表无法覆盖指定日期 |

有效期使用左闭右开，`from <= t AND (to IS NULL OR t < to)`。查询日期本身仍遵循 ResolvedTime 闭区间。DATE 用业务日比较，时间戳统一到明确时区和同一精度。仅有日期而一天内多次变更时拒绝。来源以含结束日表达时只允许在声明的 DATE 转换规则下规范化，溢出或哨兵日期须明确约定。

**发布前全量校验**

- 按完整业务键分区，检查键和起点非空、结束晚于开始、同键起点唯一、最多一个开放区间且必须最后。比较当前起点与之前所有区间的最大结束时刻；此前存在开放区间也判重叠。只比较上一行会漏掉完全嵌套的区间。
- 要求连续历史的关系遇到空档直接阻止。即便允许业务停用期，实际参与的每个事实也必须匹配唯一目标。先验证事实行标识唯一且非空，再按完整事实键分组做左关联，检查非空目标键计数恰为 1。不能用 COUNT(*) 判断未匹配，不能只比较汇总前后总行数。
- 禁止用 DISTINCT、取最新一条或首条来掩盖重复。重复和空档只返回类型及授权计数，不回传原始键。无法完成全量验证时保留草稿。

**防止发布后数据变化。** 检查通过不保证明天也成立。首版区间关联只在具备可靠冻结批次的同源数据上启用，绑定事实和维表的双侧批次。运行时取数前检查批次，完成后重验，任一侧变化即作废，缓存命中也要检查。数据源没有可靠批次时仅推荐预处理版本键或人工建模，不使用小时令牌作证。后续再评估同一数据库快照内的校验与查询，不能用两条独立连接假设一致。

**编译器改动。** 在 DatasetSpec 与发布后的 Dataset 之间加入类型化时间绑定，跟随已校验的 join alias，旧 Join 未声明时走原路径。由引擎按方言生成结构化条件并绑定观察时间参数。同步修改 [BaseTables.from](../../backend/bi-engine/src/main/java/io/staffos/query/compile/BaseTables.java)、分段列收集、权限、字段血缘和参数顺序。受限日期关系的取值搜索不能使用只读维表的优化分支，必须经同一时间与权限约束；实现前禁用此类候选。语义层不接受客户端输入的 on 字符串。禁止通过日期提示改变指标取数，底表选择仍经 Dataset.baseTables 和现有分段逻辑。

## 5. 发布、回放与效果评价

### 5.1 状态与事务

DRAFT → VALIDATING → REVIEWABLE → SUBMITTED → APPROVED → PUBLISHED。检查失败回 DRAFT，审批拒绝生成新修订继续修改。父版本、证据、权限或依赖变化进入 STALE，需重验并重新提交。已发布版本不可改，恢复只能以旧内容创建新提案。管理员不能越过提交与审批分离。

1. 锁定本租户草稿修订和依赖清单，校验引用闭合、字段类型、键、基数、时间、循环派生依赖与归属。对象间可相互导航，只有计算和派生依赖必须无环。
2. 先执行[影响分析](impact.md)和已验证问句试编译。当前引用版本为 0，草稿变更传已保存版本。试编译不得查业务数据、发布、通知或写入学习信号。需要数据校验时，从独立入口显式发起。
3. 另行运行授权的全量校验和 W7 对账。对候选模型与当前模型使用同一冻结批次、相同权限和同一独立控制数。只用 `SemanticModel.verifiedQueries(tenant)` 读取本租户已验证问题。盲测题、首次成绩与审批示例严格分离。
4. 审批页显示依赖变化、受影响资产、编译回归、未能验证项、业务对账与允许操作。对账差异预期改变时须先由财务重新确认业务口径与控制版本，不能改原成绩。越权、重复计数、不可编译、错误执行或必要证据缺失禁止生效。
5. 发布事务重新验证操作者、审批分离、父修订、绑定版本、有效期和校验引用，使用条件更新锁定 bundle，原子替换语义快照并写发布记录。提交后派发索引更新，失败可幂等重试。并发发布只允许一方成功。节点目录落后时拒绝新版本请求并提示刷新，不能混用两份模型。
6. 上游数据集、指标和权限单独变更时也反查本体边。禁止破坏已生效的必要绑定。权限收紧必须立即生效，即使索引未刷新；依赖失效的路径停止服务，不能阻止撤权。

### 5.2 API 草案

路径均在 `/api/v1/ontology` 下。请求不接受租户、执行用户或审批身份。读操作先过滤再搜索和分页。所有变更带 expectedRev，异步提交带 Idempotency-Key，同键不同负载返回 409。只允许本租户授权的数据管理员编辑，审批人为另一名具备对应审批权限的人员。

| 方法与相对路径 | 输入 | 输出 |
| --- | --- | --- |
| GET /catalog | kind、domain、q、cursor | 权限内的定义、修订、可用关系和支持的时间角色 |
| GET /assets/{id} | 可选 rev | 当前可访问的属性、指标和版本。草稿仅治理人员可见 |
| POST /drafts | kind、baseRef、definition | draftId、rev、缺项列表 |
| PUT /drafts/{id} | expectedRev、definition | 新修订，废止旧校验 |
| POST /drafts/{id}/suggestions | rev、允许的建议类型 | 来源、候选、假设和拒绝码，不自动写入 |
| POST /drafts/{id}/adopt | expectedRev、candidateId | 已重验的草稿或关联治理提案 |
| POST /bundles | 已保存的修订及父版本 | bundleId、rev、依赖清单 |
| POST /bundles/{id}/validate | rev、mode=COMPILE 或 DATA、可选冻结批次 | 202 与 runId。DATA 另验授权和配额 |
| GET /validations/{runId} | 无 | 进度、违规代号、可见影响、证据版本与过期时间 |
| POST /bundles/{id}/submit | expectedRev、validationRefs | 审批单、固定清单和版本 |
| POST /bundles/{id}/review | expectedRev、决定、理由分类 | APPROVED 或退回。不得自审 |
| POST /bundles/{id}/publish | expectedRev、approvalRef | 发布修订或 STALE，不接受替换内容 |
| POST /assets/{id}/restore-draft | sourceRev、expectedRev | 新草稿，既有版本继续生效 |
| GET /releases/{id}/outcomes | 时间窗口、允许的分组 | 前后样本数、比例、缺失状态和观察条件 |

不可见对象统一按不存在处理。公开原因码包括 AMBIGUOUS_OBJECT、TIME_ROLE_REQUIRED、GRAIN_MISMATCH、INTERVAL_OVERLAP、UNMATCHED_FACT、SCOPE_UNPROVEN、EVIDENCE_STALE。权限不足时仅给通用说明，禁止以错误细节透露不可见关系。用户实际取数仍走现有问数和查询入口。

### 5.3 发布效果如何判断

- **固定回归。** 发布前比较相同授权案例的编译结果、指标版本、筛选、时间、分组、权限与结论。新错误执行、越权和错误归因目标均为 0。旧问句解析失败必须列出，不能只汇报通过率。
- **线上观察。** 建议比较发布前后各 14 个完整业务日，按租户、场景、模型版本和权限类型匹配。统计一次首问及其相关澄清作为一个任务。使用已授权、去标识的任务关联，不能可靠关联时不统计该项。验证与系统演练流量排除。
- **分母。** 澄清后解决率为得到可核对答案的澄清任务数除以有澄清的任务数；纠正率为发生明确纠正的已答任务数除以已答任务数；错误率按独立复核样本统计，另列待复核。未收到差评不能计为正确。无样本不显示 0%。数据源、模型或权限同时变化时标出不可直接比较，不声称提升由本次发布造成。
- **回退。** 发现错配先暂停受影响关系的自动选择。影子模式保持原回复。已依赖该关系的问句必须重新澄清或拒绝。恢复定义、指标、词义各走自身审批。对照期间不将治理例题和盲测原文送回训练、学习或索引。

## 6. 交互、上线和测试

**使用流程。** 数据管理员从已有建模页进入“业务对象”，依次确认身份键、属性、事件、关系、时间角色与样例核对。候选展示依据和风险，默认不勾选未经确认的建议。复用现有影响分析图和可展开路径，另备键盘可操作的文字列表。业务人员从问数口径卡查看“按回款日归属”与口径版本，选择其他归属后发起独立查询，保留输入草稿。窄屏先列定义再展示关系。

**分批启用。** 所有节点完成兼容读取后，先开放只读目录，再开放草稿建议、影子解析、单边受控查询、版本键关联，最后在有冻结批次的数据上尝试区间关系。各能力按租户启用。关闭增强不改已发布语义，依赖新条件且无法兼容的查询明确停止。降级旧二进制之前须先冻结发布并验证快照可读，不能丢失新增定义。

| 测试组 | 应覆盖的反例 | 关联回归 |
| --- | --- | --- |
| 定义与隔离 | 同名跨租户、缺归属、共享资产撤权、旧快照重载、服务重启、双节点版本差 | TenantIsolationTest、TenantOwnershipTest、TenantViewTest、ArchitectureTest、@metric-access |
| 建议与采纳 | 敏感样本、同名异义、样本全命中但全量有重复、采用后结构变化、草稿未发布 | AutoModelerTest、AutoModelApiTest、FieldValueProfilerTest、RuleAdoptionApiTest、@auto-model、@sql-rules |
| 编译与数值 | 两订单三回款、前导零复合键、一天多次迁移、区间重叠嵌套、零匹配、分段边界、时区、缓存批次切换 | CompilerSnapshotTest、SegmentedTablesTest、LineageTraceTest、TimestampFieldTest、DialectContractTest、RealDatabaseTest、@date-switch、@field-lineage |
| 问数与召回 | 重名区分字段无权、当前与历史两义、限定数据集、残留条件、影子保持原答 | EntityNamesTest、DatasetChoiceTest、PinnedDatasetTest、QuestionEvaluationTest、GraphAssistTest、@dataset-choice、@dialogue |
| 发布与恢复 | 旧证据、评估后撤权、自审、并发提交、索引失败、回滚新提案、无样本 | ImpactApiTest、ImpactPathsTest、HintGovernanceApiTest、LearningApiTest、ApiContractTest、@impact、@hint-governance、@learning |

新增浏览器场景建议为 @business-object、@historical-region、@ontology-release。落地按 [AGENTS.md](../../AGENTS.md) 和[建模回归规则](../regression/modeling.md)追加完整门禁，使用隔离数据和本地替身。旧语义未启用新能力时 SQL、绑定顺序、权限、回放、回答和默认开关均须保持兼容。真实数据库、跨节点和企业材料验收仍待执行。
