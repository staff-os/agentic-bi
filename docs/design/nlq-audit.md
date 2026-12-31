# 问数与自动建模的规则审查

后续扩展见[整库建模的模型推断与实体消歧](semantic-inference.md)。模型仅参与候选别名的提议与反查，发布口径与跨表身份证据独立核验。

本次审查覆盖数据源同步后的字段推断、整库规划、候选审核、语义发布、问句解析、追问、单表推理和执行前核对。重点检查一条规则能否仅凭物理名字、显示文案或者相似字串，替用户决定业务含义。扩展词汇的操作步骤见[语言包](language-packs.md)。建模与问数试点见[P3 交付说明](nlq-p3-delivery.md)。

## 1. 一条查询需要哪些证据

| 阶段 | 可用证据 | 缺失、冲突时的行为 |
| --- | --- | --- |
| 建模 | 列类型、列注释、主外键、已同步目录、授权范围内的验键结果 | 保留原始名称，缺单位不做量纲换算，敏感键留给人工核实 |
| 命名 | 明确声明的别名、可以完整翻译的词素、已绑定的共享维度 | 未知词素保留原名，同名异义不合并 |
| 发布 | 当前租户被确认的草稿、有效口径和敏感级别 | 不自动发布，不因可推断别名就增加取值权限 |
| 召回 | 当前身份能使用的目录、已发布别名和可见取值 | 可以推荐或澄清，召回得分不能生成查询权限 |
| 解析 | 用户当前表达、已确认上下文、能定位到字段的词组 | 不把未解释的输入当作无意义填充词，歧义需要澄清 |
| 取数前 | 原句各个条件与 SemQ 的字段、运算、数值、单位、逻辑及范围 | 缺少关键条件、运算方向相反或换算证据不足时拒绝该方案 |

## 2. 自动建模

- [IdentifierWords](../../backend/bi-domain/src/main/java/io/staffos/modeling/IdentifierWords.java) 处理分隔符与驼峰。列名中的短字串不能单独证明列的角色。[FieldInference](../../backend/bi-domain/src/main/java/io/staffos/modeling/FieldInference.java) 按数据库类型名识别数值，地理点和时间区间不因包含整数类型的字母而可求和。
- [TableKind](../../backend/bi-domain/src/main/java/io/staffos/modeling/TableKind.java) 表示内部表角色。能否生成度量、计行，以及历史表和桥表的处理由角色决定。中文标签只用于展示。目录初筛、自动建模与整库候选沿用同一套结构判断。
- [ModelConcepts](../../backend/bi-domain/src/main/java/io/staffos/modeling/ModelConcepts.java) 按完整词素组合展示名，保留来源注释与人工命名。移除能由词素组合的整列翻译。保留约定缩写和少量不能直接逐词翻译的名称。名称只能提出建议。
- [IdentifierSensitivity](../../backend/bi-core/src/main/java/io/staffos/common/IdentifierSensitivity.java) 给建模、预览和值域探测提供同一套敏感线索。电话缩写按独立词、驼峰和上下文识别，避免拼接普通词的尾部和下一词后误判。明确的敏感证据仍受保护。[SpecCompiler](../../backend/bi-domain/src/main/java/io/staffos/modeling/SpecCompiler.java) 也检查没有映射成业务字段的物理列。隐藏字段不能因没有映射就成了公开列。
- [StockSnapshot](../../backend/bi-domain/src/main/java/io/staffos/modeling/StockSnapshot.java) 识别时点数量，区分期末、变动量与警戒值。物理名里的数量缩写不能证明具体单位。内置演示仓库改由源列注释声明原有的计件单位。自动建模回归另建同名、无注释的表，要求停止生成该指标。没有用其他业务域的已发布指标为当前用户补齐单位。

## 3. 召回、解析和执行

[TermVectors](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/TermVectors.java) 在当前可见目录内建立名称和别名索引。完整名称优先，在推荐路径分离句首时间词。数量简称只有唯一归属时才给候选加权。名称重复时取消额外权重。本地缓存版本已更新。不同语言的新词应进入对应语言包，租户的业务别名应进入语义模型。

[RecordLanguage](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RecordLanguage.java) 使用记录身份、度量、量词与状态字段构造局部说法。问记录数、问不同对象数和问金额的要求分开处理。不能只凭业务名推断唯一键。向量候选缺计量证据时不能默认落到金额。内置词义建议依旧只提供待确认选项。

[MemberComplement](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/MemberComplement.java) 给维度成员增加可选的 `excludedBy`。例如模型若把“外送”定义为“排除留样”，可在“留样”成员上声明。只在全部相关数据集都可用、维度权限满足且唯一命中时采用。已有同名实际成员、声明冲突、指标不可访问或旧模型未声明时，不能借用这一解释。排除一个成员会包含其他多个取值，发布前需确认这正是业务要求。

[LanguageWindow](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LanguageWindow.java) 与时间改问共用相对时间语义，时间粒度不能截断完整的已授权维度名。[GroupingTerms](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/GroupingTerms.java) 区分筛选和分组的作用范围。[MetricSequence](../../backend/bi-agent/src/main/java/io/staffos/agent/MetricSequence.java) 只在每个指标都有唯一、互不重叠的原文位置时调整输出顺序。先升序再取前几项不能改为降序。

[NumericComparison](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/NumericComparison.java) 统一前后置比较词。逐行筛选和分组后的汇总门槛分别绑定。新分组问句出现悬空门槛时要澄清，已有分组结果上的明确追问仍可沿用原有范围。

[MetricQuantity](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/MetricQuantity.java) 从完整单位中解析倍率，用十进制精确换算。不能精确表示的临界值不做近似，币种、包装规格及不同量纲不互猜。[TableExecutionCheck](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/TableExecutionCheck.java) 逐个消耗匹配的条件，检查多重数值条件的连接关系。单表模型提出的列仍要有独立依据。少量弱同义词只能辅助复核已有货币列，不能新增候选、覆盖明确字段或解决重名。

## 4. 继续维护的边界

| 情况 | 维护方式 |
| --- | --- |
| 增加语言 | 先识别已有语义键能表达的内容。语序、范围或词形规则发生变化时添加结构解析和最小反例。词组必须是字面量 |
| 增加业务 | 使用来源元数据与业务审核。不要向公共语言包加入客户字段、题目、期望 SQL 或只对某库有效的反义映射 |
| 物理身份不确定 | 检查敏感分类及可审计的键证据。禁止通过库名、容器词或管理员身份豁免 |
| 正则审查 | 优先检查长串业务名、跨词命中、无条件删除原文及权限相关分支。数字、标点、边界与有限句法仍可使用正则。复杂的成员前缀、配对从句和口语计价仍有长模板 |
| 核对效果 | 固定题回归与新业务首测分开。按任务和轮次分别记录真实值、列顺序、正确停止、错误执行和未核实。全自动起点使用原始业务库，不为盲测补词义或选表 |

## 5. 回归入口

- 建模与权限检查使用 IdentifierSensitivityTest、StructureEvidenceTest、PhysicalColumnProtectionTest、FieldValueProfilerTest、AutoModelerTest、DatabasePlannerTest 和 ModelingPlanApiTest。
- 问数检查使用 TermVectorsTest、MemberComplementTest、MetricSequenceTest、ThresholdProofTest、TableWordingTest、MultilingualQueriesTest、ConditionalQueriesTest、QueryRequirementsTest、EditRecoveryTest、HintResolverTest 和 QuestionEvaluationTest。
- 用 `node backend/verify.mjs --clean` 覆盖后端生命周期。语义 IR 对照另开启 `-Dbi.eval.nlu=true`。浏览器至少覆盖自动建模、整库建模、试点、多轮计算、数据集选择、澄清编辑和复用。相关门禁见[问数回归规则](../regression/nlq.md)。
- 独立材料、原始回答、评分器、答案和逐题对照均留在仓库外。修正后重新跑同一批属于工程复测，不能改写封存的首次成绩。
