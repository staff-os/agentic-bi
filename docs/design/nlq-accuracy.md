# 智析 BI 如何把业务问题算对

**从自动建模、业务本体到语义查询的实现与改进建议**

后续实现见[三项 P0 技术设计与验收](nlq-accuracy-p0.md)。主线已增加[对话内的对象问数](unified-business-questions.md)，下文保留原分析时点的入口和评测记录。

> 本文核对仓库提交 `7734a9bf`。依据为运行代码、配置默认值、测试评分器、固定题集和公开技术资料。文中的门店例子用 SQLite 独立复算，未调用智析 BI 服务。历史跑分单独标注。本次没有复跑 Java 评测、连接真实业务库或核实部署开关。

同一家企业的两家分公司，各有一家编号为 01 的门店。用户想知道上月哪些门店的实收达标。如果用门店号关联交易表和门店表，数据库会很顺利地把同一笔交易分给两家店。即使模型一字不差地理解了问题，最后的数字也会错。

**智析 BI 把准确性分散在三个时间点。** 建模时要说清一行代表什么、哪些数能相加、哪些表能连。问数时要把用户说的每个条件放进正确的计算步骤。出数时要让人看得见实际采用的口径、范围和依据。现有系统在前两步已经做了大量约束，最值得补的是把三步串起来验证，尤其是源数据变化、用户换入口和连续追问之后。

读者可以先看第 1 节的算例、第 6 节的默认配置和第 8 节的优先级。开发排查可沿第 2 至 5 节的源码链接逐步跟踪。[早期设计](nlq-architecture-and-generalization.md)保留了旧基线。本文按后续代码重新梳理，整库生成草稿、行身份传递和模型反查已在当前版本实现。

![问数架构。建模和发布后，普通对话与对象问数分别生成语义查询，再由引擎校验和执行。](diagram/nlq-accuracy.svg)

## 1. 一道题可以暴露四种错误

> 上月按门店统计，先只算单笔实收超过 100 元的交易，再列出合计超过 200 元的门店。

假定本题的实收指支付成功时的原始实收，未扣后续退款。以下记录全部在上月，金额单位为元，每笔支付占一行，用户可以看见三个门店。门店用「组织 + 店号」识别，展示名在这个小例子里恰好唯一。

| 组织 | 店号 | 门店 | 各笔支付 | 先剔除单笔 ≤ 100 | 再判断合计 > 200 |
| --- | --- | --- | --- | --- | --- |
| A | 01 | 甲店 | 120、120、80 | 240 | 保留 |
| B | 01 | 乙店 | 160 | 160 | 剔除 |
| B | 02 | 丙店 | 110、90、70 | 110 | 剔除 |

**正确答案只有甲店，240 元。** 如果第一笔 120 元分两次退款，分别退 30 和 10 元，本题仍应给出 240 元。退款金额不参与这个口径。修改计算的一个环节，结果就变了。

| 人为引入的错误 | 同一份数据上的实际结果 | 应在哪一层防住 |
| --- | --- | --- |
| 只用店号关联 | 甲店、乙店各 400 | 建模时核对完整复合键，编译时复核适用的关联 |
| 丢掉单笔门槛 | 甲店 320，丙店 270 | 语义计划必须同时有逐行筛选和汇总后筛选 |
| 先把每笔支付左连到退款明细 | 甲店 360 | 识别两份事实的粒度，避免一笔支付因两次退款出现两遍 |
| 用 `SUM(DISTINCT 金额)` 补救重复 | 空结果 | 两笔真实交易金额相同，按交易身份处理重复才有意义 |

下方是复算用的独立 SQL。它只解释这组数据的算术，不代表自然语言入口已经能自动处理这道复合题。真实模型还需验证支付状态、支付时间、币种、记录身份、门店分组键和权限。

```sql
WITH
  shops(org, shop, label) AS (
    VALUES ('A','01','甲店'), ('B','01','乙店'), ('B','02','丙店')
  ),
  paid(id, org, shop, amount) AS (
    VALUES (1,'A','01',120), (2,'A','01',120), (3,'A','01',80),
           (4,'B','01',160), (5,'B','02',110), (6,'B','02',90), (7,'B','02',70)
  ),
  refunds(id, amount) AS (VALUES (1,30), (1,10))
SELECT s.label, SUM(p.amount) AS total
FROM paid p JOIN shops s ON p.org=s.org AND p.shop=s.shop
WHERE p.amount>100
GROUP BY s.label
HAVING SUM(p.amount)>200;
```

在智析 BI 中，期望看到的中间结果是下表。字段名用业务含义表示，并非可直接提交的接口参数。

| 用户的词 | 在查询中的位置 | 验证办法 |
| --- | --- | --- |
| 上月 | `time.range`，按支付时间取上个自然月 | 月末跨日退款不能改变本月支付额 |
| 单笔超过 100 元 | `filters`，对原始支付金额严格大于 100 | 插入恰好 100 元的交易，结果应不变 |
| 按门店 | `dimensions`，使用已验证的门店身份或唯一分组键 | 改成同名门店，仍要能分开统计 |
| 实收合计 | `metrics`，绑定已发布口径及加法规则 | 再插入一笔同额支付，应增加 120 元 |
| 合计超过 200 元 | `having`，在每组求和后判断 | 将乙店唯一一笔改为 200 元，仍不入选 |

假设发布时将支付事实命名为 `payments`，用 `store_key` 唯一表示「组织 + 店号」，原始单笔金额字段为 `paid_amount`，合计指标为 `paid_total`。按 [QueryParser](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/QueryParser.java) 的协议，目标计划可写成下面的示意形式。它使用虚构目录，未在服务中注册或执行。

```json
{
  "version": "semq/v1",
  "dataset": "payments",
  "metrics": ["paid_total"],
  "dimensions": ["store_key"],
  "time": {"range": "last_month"},
  "filters": {"field": "paid_amount", "op": "gt", "value": 100},
  "having": {"field": "paid_total", "op": "gt", "value": 200}
}
```

一个快速排查办法是先看这份计划。若缺少 `filters`，应回查语言理解和条件保留。如果两处门槛都在，结果却是 360，就应继续核对指标定义、表关联和支付行是否重复。

## 2. 自动建模如何从表结构得到可查询的口径

### 2.1 先固定范围，再决定哪些表值得建

管理人员先同步目录。[PlanCatalog](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanCatalog.java) 固定租户、权限、来源修订、同步批次、语义版本和所选表结构。[DatabasePlanner](../../backend/bi-domain/src/main/java/io/staffos/modeling/DatabasePlanner.java) 对每张选定主表构造一份候选，[PlanTable](../../backend/bi-domain/src/main/java/io/staffos/modeling/PlanTable.java) 结合键、时间列、度量、注释和表结构判断角色。目标描述帮助排序，不能补造缺失的键或业务规则。

| 角色 | 系统要弄清的问题 | 批量建模的处理 |
| --- | --- | --- |
| 事实表 | 一行是一笔支付、一件商品还是一次退款 | 分开建候选，找主时间与可用度量 |
| 快照表 | 每天每个对象是否只有一条存量记录 | 核实对象、日期、单位与快照含义，限制跨期求和 |
| 维表 | 被引用的一端能否唯一找到门店 | 作为关系候选，避免凭空生成可加指标 |
| 历史表、桥接表、无法判断的表 | 归属在哪个时点有效，是否一对多，需要何种分摊 | 留待复核或阻止自动创建 |

[PlanDraft](../../backend/bi-domain/src/main/java/io/staffos/modeling/PlanDraft.java) 输出 `READY`、`REFERENCE`、`REVIEW` 或 `BLOCKED`。只有第一种允许选中创建草稿。即便进入 READY，也还需要确认业务定义。批量流程不会把同名的已有数据集直接覆盖。

**目录分析和有限验键提供的证据强度不同。** 默认只读已同步的目录，能看见主外键声明，无法判断孤儿记录。选择有限验键后可在授权表集内核对实时键、维表完整键唯一性与主表匹配情况。[RelationFinder](../../backend/bi-domain/src/main/java/io/staffos/modeling/RelationFinder.java) 的主表匹配有样本边界。即使前面的记录都匹配，后续仍可能出现找不到门店的支付。整库自动采用关联还要求完整、唯一、状态合格且有声明外键。单表入口 [AutoModeler](../../backend/bi-domain/src/main/java/io/staffos/modeling/AutoModeler.java) 则允许逐项预览与选择。两者的自动采纳条件不能混用。详见[整库建模的预算与范围](database-modeling-p1.md)。

### 2.2 字段能做什么，取决于哪些证据

[ModelConcepts](../../backend/bi-domain/src/main/java/io/staffos/modeling/ModelConcepts.java) 先描述字段，[MetricIdeas](../../backend/bi-domain/src/main/java/io/staffos/modeling/MetricIdeas.java)、[MeasureBasis](../../backend/bi-domain/src/main/java/io/staffos/modeling/MeasureBasis.java) 和 [StockSnapshot](../../backend/bi-domain/src/main/java/io/staffos/modeling/StockSnapshot.java) 等分别处理建议、已有计量依据和存量。几个最容易影响最终数字的判断如下。

- **身份与计数。** 订单行数、订单数、客户数是三个统计对象。只读目录分支会排除自动建议中的去重计数。缺少可信身份时，不能因为字段叫「编号」就将行数解释为人数。
- **数量与单价。** 单价是每件还是每箱，金额以元还是万元记录，都会影响乘法。[PriceBasis](../../backend/bi-domain/src/main/java/io/staffos/modeling/PriceBasis.java) 核对计价基准。需要逐行计价时，[RowCost](../../backend/bi-engine/src/main/java/io/staffos/query/compile/RowCost.java) 绑定两个输入。在价格有变化的情况下，数量合计乘平均单价往往会错。
- **存量与流量。** 销售额可跨天相加。每日库存直接相加会反复计算同一件货。半可加指标允许在同一时点跨对象汇总，跨时点采用相应期末规则。某仓库漏报时，最后有效日的合计仍可能不完整。
- **词义和密级。** [BusinessGloss](../../backend/bi-domain/src/main/java/io/staffos/modeling/BusinessGloss.java)、[BusinessTerms](../../backend/bi-domain/src/main/java/io/staffos/modeling/BusinessTerms.java) 从注释中的明确别名、完整词素和业务标签提取候选，保留单位和限定词。已有名称优先，多个对象争用同一名称时不自动合并。源字段可求和也不能推出「净收入」包含哪些退款、税费和取消条件。

### 2.3 模型在整库建模中能够决定什么

[SemanticSubject](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticSubject.java) 筛选可用的公开字段。维度要能唯一定位来源，度量限于符合条件的直接可加求和。[SemanticInference](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticInference.java) 将同源重复请求合并，最多处理 60 个对象，每批最多 12 个。候选词要经过四步复核。

1. 用序号、角色、短标签、标识符词素和单位请求候选别名。此处不需要原始记录、连接配置或整段注释。
2. 若有候选，就把字段反序、重新编号、打乱原有对应线索，让同一模型将词匹配回字段，也允许放弃。
3. [SemanticProtocol](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticProtocol.java) 校验结构，[InferredTerms](../../backend/bi-domain/src/main/java/io/staffos/modeling/InferredTerms.java) 排除被占用的词、角色冲突、跨字段归属不唯一的词。只有生效模式可以把通过复核的词加入候选。
4. [PlanLedger](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanLedger.java) 保留审核依据。确认时服务端重建基础方案并复核选择和签名，恢复任务无需重新生成同一组别名。[ModelingService](../../backend/bi-domain/src/main/java/io/staffos/modeling/ModelingService.java) 发布前再检查关联和身份依据。

例如，模型把「实收金额」叫作「净收入」，两次都选中同一列，只能说明模型前后一致。业务上是否需要扣退款仍要查指标定义。**这条模型路径能补词，不能批准公式、创建新关系或替管理员发布。** 关闭推断也不会删除已经发布的别名。详见[语义推断协议](semantic-inference.md)。

## 3. 自动本体构建究竟自动到了哪一步

本体在这里解决的是「业务里有什么东西、怎样识别它、发生过什么、彼此怎样关联」。以门店为例，数据集规定支付表怎样取数，本体进一步表达门店由组织和店号标识、支付发生在哪一天、这家店当时归哪个区域。系统还维护受审的业务词义，帮助把「收了多少钱」对应到合适的指标。这几种信息的可信程度不同。

### 3.1 从已发布数据集生成六类建议

[OntologyAdvice](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyAdvice.java) 的 `suggestions` 会根据入口分两步工作。从数据集进入时先建议对象。已有业务定义后再补充字段、事件、关系、指标和概念。以下是对实际候选逻辑的归纳。

| 候选 | 依据与限制 | 采用后的去向 |
| --- | --- | --- |
| 对象 | 从已发布修订读取行身份依据，要求完整键组对当前用户可见 | 新对象草稿 |
| 属性 | 可见字段、语义类型、主时间、可用单位与画像摘要，跳过已有属性 | 当前定义的新修订 |
| 事件 | 主体对象须有对应的已发布修订，时间字段提供发生时间候选 | 引用具体主体版本的事件草稿 |
| 关系 | 来源和目标同域同源，目标的每一项身份字段都要按字段键或共享维度及类型唯一配对 | 关系草稿，另行验证基数和数据 |
| 指标 | 有主时间、允许求和、有金额语义且通过排除规则的原始度量，可建议简单合计 | 指标草稿，继续核对筛选与试算 |
| 业务概念 | 已绑定指标、单位与对象名称提供提议基础，需要补充受权短语和正反例 | 词义治理提案 |

这里有两处容易误解的实现细节。

第一，**新建数据集已能将复合身份传给本体**。采用时可保存 `grainEvidence`，包含有序字段、依据类型、来源版本、摘要和是否仅本批有效。发布时复核，[GrainReview](../../backend/bi-domain/src/main/java/io/staffos/modeling/GrainReview.java) 读取已发布依据。普通受管数据集若缺证据或看不全键组，`OntologyAdvice.objects` 返回空。代码管理的目录还保留兼容分支，可用单一标识字段或候选维度、时间字段交给人核实。早期设计提到的身份传递缺口在这里已得到部分解决。

第二，**同一个名字不能证明是同一个实体**。[EntityIdentity](../../backend/bi-domain/src/main/java/io/staffos/modeling/EntityIdentity.java) 和 [SharedDimensions](../../backend/bi-domain/src/main/java/io/staffos/modeling/SharedDimensions.java) 核对实体来源、角色、字段类型、完整键对或码表含义。[RelationStamp](../../backend/bi-domain/src/main/java/io/staffos/modeling/RelationStamp.java) 区分目录声明和实时验键依据。支付门店和退款办理门店可能引用同一张门店表，但业务角色仍可能不同。整库建模对齐共同维度和本体建议关系是两套判定，后者即使找到候选也不自动取得执行资格。

### 3.2 发布定义和许可关联执行是两件事

`OntologyAdvice.adopt` 要求确认假设，重新构造当前候选，检查修订、候选标识与单位。[OntologyGovernance](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyGovernance.java) 按草稿、可评审、提交、审批、发布流转，作者和提交者不能自审。已发布引用固定到具体修订，避免上游悄悄换掉下游正在使用的定义。

涉及受控关系时，[OntologyReleases](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyReleases.java) 将目录校验、试编译、冻结批次上的数据校验和独立审批分开。目录校验可发现缺字段，数据校验才能发现重复键、未匹配或重复匹配。代码中发布校验凭证有 24 小时有效期，内容或批次变化还能让凭证提前失效。没有独立控制表时，结构与数据完整性通过仍不足以证明和财务账相符。详见[业务对象与发布包](w8-business-ontology.md)。

### 3.3 已有知识怎样进入系统

| 知识来源 | 能帮助解决的问题 | 不能由此推出的结论 |
| --- | --- | --- |
| 已有报表 SQL | [QueryRuleExtractor](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/QueryRuleExtractor.java) 用 Apache Calcite 解析 SQL 语法树，识别关联、条件、CASE 和聚合，[RuleValidationGate](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/RuleValidationGate.java) 和采纳流程限制可表达的规则，保留来源供变更核查 | 不执行来源 SQL。若无法等价保留过滤与关联，就不能删掉难处理的部分再当作原指标 |
| 字段画像 | [FieldValueProfiler](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/FieldValueProfiler.java) 提供允许的值域统计和兜底编码提示，[ProfileBinding](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/ProfileBinding.java) 校验采集时的来源和字段绑定 | 敏感列不采样原值。旧画像、无唯一来源或行权限不适用的画像不能充当当前用户的成员证据 |
| 受审词义与向量 | [HintResolver](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/HintResolver.java) 结合业务动作、量纲、范围、有效口径过滤建议。可选向量路径还用正反例约束相似词 | 语义接近不足以确定用户要退款金额还是退款笔数，推荐仍需确认 |
| 目录图 | [GraphAssist](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/GraphAssist.java) 对已知分组、取值和数据集求交集，最多试编译 8 个候选、提供 4 项 | 这条路径使用进程内的授权目录图，不依赖 Neo4j，也不替用户选择指标 |

普通问数可以直接使用已发布的数据集和指标。没有建立完整对象目录，也可以问单表销售额。需要历史归属、受控跨事实分析时，业务对象、关系版本和验证凭证才承担额外职责。这一点决定了排查顺序。单表金额算错，先看指标绑定和原始数据，不能先假定是图谱缺边。

## 4. 一句话怎样变成可执行的计划

### 4.1 接收、恢复与分流

1. **接收消息。** 前端提交 `POST /api/v1/sessions/{id}/messages`。[SessionController](../../backend/bi-app/src/main/java/io/staffos/app/web/SessionController.java) 解析当前身份、文件和数据集范围，调用 `reserveAsk` 占用会话，校验模型选择再派发。普通异步请求的 202 表示已接收。服务端事件按序号回传，断线回放和写入请求分离。同实例的会话占用不能当作跨实例互斥保证。
2. **恢复选择。** [AgentService](../../backend/bi-agent/src/main/java/io/staffos/agent/AgentService.java) 的 `processQuestion` 先让 [ChoiceReplay](../../backend/bi-agent/src/main/java/io/staffos/agent/ChoiceReplay.java) 校验点选和来源，再由 [Dialogue](../../backend/bi-agent/src/main/java/io/staffos/agent/Dialogue.java) 分流。帮助、闲聊、查目录、解释口径等请求可以直接处理。对象定义解释还可在控制器中提前返回。错把一句定义咨询当成统计请求，本身就是准确性问题。
3. **处理上下文。** 新问题、限定范围和追问分开处理。[EditHistory](../../backend/bi-agent/src/main/java/io/staffos/agent/EditHistory.java) 核对可用的成功起点、权限和版本。上一轮已经失败时，不能擅自从更早的回答中借一个指标。已点选的条件需要保留，失效选项要求重新确认。
4. **选择分支。** 符合条件的语言试点可经 [LanguageRouting](../../backend/bi-agent/src/main/java/io/staffos/agent/LanguageRouting.java) 直接得到解释，进入 `respond`。普通查询走 `answer`。归因和报告走 `propose`。意图分类只参与分流，不能授权执行。

临时文件有独立边界。[QuestionFiles](../../backend/bi-app/src/main/java/io/staffos/app/store/QuestionFiles.java) 解析本人可用的附件，控制器将模型选择设为 `rules`，计算范围限于所选工作表。普通汇总默认整表，无日期的表也可用。日期筛选和对比仍需要日期依据。文件不会自动变成企业正式指标。见[文件问数](question-files.md)。

### 4.2 它如何选择表、列、指标和取值

普通 `answer` 先取 `semantics.current(scope)`。[EntityLookup](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/EntityLookup.java) 在当前身份和限定范围内识别实体、名称与成员。必要时 `QueryService.values` 会受权限约束地探测成员。**最终统计尚未执行时，部分路径已经可能读取受权维度值。** 这与整库建模的只读目录模式不同。

指定表的首问由 [TableIntent](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/TableIntent.java) 等检查指向的列和未解释的词。通用路径由 [RoutedParser](../../backend/bi-app/src/main/java/io/staffos/app/config/RoutedParser.java) 选择规则或已配置模型。[DatasetPicker](../../backend/bi-agent/src/main/java/io/staffos/agent/DatasetPicker.java) 处理限定范围、指标歧义和可答性，[DatasetChoices](../../backend/bi-agent/src/main/java/io/staffos/agent/DatasetChoices.java) 只在适用条件下评估自动选表。用户明确选表后，若要求的维度只在别的表里，应改问或提示范围冲突，不能偷偷删掉分组。

在大目录里，[SemanticQueryContextPacker](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SemanticQueryContextPacker.java) 先筛可查询指标和可见维度，再合并原文命中、多语言召回、目录推荐和词组相似度。指标不超过 20 个时保留小目录。超过时按 15 个指标、24 个维度的预算补齐，优先保留明确命中。代码先收集直接命中，不能把补齐预算解释为所有输入的硬上限。模型示例最多 3 条，还要经租户许可和当前范围试编译。

要区分两种「用过的好问题」。**已验证问题精确匹配**可直接复用受审的 SemQ。**相似示例**仅供模型理解，不能决定用户本次问了什么。前者在规则路径本地处理，后者外发受 `BI_LLM_EXAMPLE_TENANTS` 限制。

### 4.3 规则和模型怎样互相约束

[RuleBasedQuestionParser](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RuleBasedQuestionParser.java) 在通用路径识别提及项，判断是否需要合并追问。对适用的新问题再检查已验证问句，解析时间、分组、排除、比较、排名和计算。结果可以是理解成功，也可以是需要澄清。[QuestionFrame](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionFrame.java) 保存能用于后续对话的结构，[SemanticQuery](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQuery.java) 则表达交给引擎的 `semq/v1` 查询。

选用大模型时，[LlmQuestionParser](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LlmQuestionParser.java) 的通用首问路径先得到规则判断。已验证命中、缺少必要计量信息或不允许模型接管的澄清会保留规则结果。其余请求让模型生成 SemQ，随后执行三道检查。

- **协议与试编译。** 解析 JSON 并尝试编译，检查当前目录、口径、权限与查询结构是否允许。对捕获的协议或编译业务异常，通用翻译循环允许一次修复。备用模型路由另算。
- **能否还原。** 将候选转为问数帧再还原，检查筛选、时间与限制是否丢失。例如看似相同的日期区间，可能一个表示本月至昨天，一个只是手填区间，下一轮「环比」所需信息不同。
- **是否保留原要求。** 已有规则解释时逐项比较指标、维度、筛选、排除、门槛、计算、时间和相关排序。否则走 `checkedCompletion` 检查补全。语义不保留就退回已有判断。规则和模型同时误解原句时，这些一致性检查仍可能一起通过。

语言与组合条件试点另有分支。[ConditionalQueries](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/ConditionalQueries.java)、[MultilingualQueries](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/MultilingualQueries.java) 可处理符合条件的组合问法。引号内成员先隔离，成员归属需要唯一证据。`DatasetPicker.checked` 对这两个来源直接做粒度和输出检查，普通路径还会走 `checkedScope` 等逻辑。验收应让同一业务要求分别走这些入口，比较实际计划，不能只在一个解析器上测试。

### 4.4 最后一次核对原句

`AgentService.respond` 调用选表结果检查、[OutputRequirements](../../backend/bi-agent/src/main/java/io/staffos/agent/OutputRequirements.java)、追问起点校验和 `QuestionCheck.verifyTurn`，通过后调用 `queries.answer`。[QueryRequirements](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QueryRequirements.java) 还会在相应解析及候选分支检查分组、时间、排名方向、成员配对、判空等要求。几个容易误算的例子如下。

| 原话 | 必须保留的关系 | 常见误算 |
| --- | --- | --- |
| 甲店的线上订单或乙店的线下订单 | 两组内部各自相与，组间相或 | 拆成门店和渠道两个多选，额外算入另外两种组合 |
| 退款额除以实收额 | 分子、分母、单位、统计范围和零分母处理 | 顺序颠倒，或平均各店退款率 |
| 金额为空的记录有多少 | 对原列判空，再统计符合要求的记录 | 把空值当成零，或对非空金额计数 |
| 改成上月，取消前十 | 换时间、去掉条数限制，保留未修改的排序和筛选 | 退回默认时间，或把按变化排名变成按金额排名 |

[QuestionCheck](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionCheck.java) 是附加检查器。它先检查筛选冲突，随后对超过 180 个 Java 字符单元的消息返回 `UNCOVERED`。追问检查也只覆盖特定换期和取消排名表达。即使配置为 ACTIVE，`UNCOVERED` 仍继续走原有保护。**没有发现矛盾和已经核实全部要求，证据强度不同。**

## 5. 同一份计划怎样算出数字

### 5.1 编译器处理业务语义

普通回答调用 [QueryService](../../backend/bi-engine/src/main/java/io/staffos/query/QueryService.java) 的 `answer`。[SemanticCompiler](../../backend/bi-engine/src/main/java/io/staffos/query/compile/SemanticCompiler.java) 将 SemQ 变成目标数据库的参数化 SQL。模型不负责选择物理连接或拼接普通问数 SQL。几个重要步骤有严格的先后关系。

1. **先定口径。** [MetricBinding](../../backend/bi-engine/src/main/java/io/staffos/query/compile/MetricBinding.java) 调用 [CaliberResolver](../../backend/bi-core/src/main/java/io/staffos/semantic/service/CaliberResolver.java)，按显式口径、可用个人口径、默认口径解析，检查可用状态与依赖。一个同名指标可能有不同公式。编译时还要找到底层原子指标和来源。
2. **检查覆盖与权限。** 分组维度必须能在对应事实中落地，行权限进入查询条件，字段访问与掩码按当前身份处理。用户选了一个自己可见的维度，不代表每份事实都支持按它统计。
3. **确定时间。** [QueryPeriods](../../backend/bi-engine/src/main/java/io/staffos/query/compile/QueryPeriods.java) 在绑定后选择业务周期，[TimeResolver](../../backend/bi-engine/src/main/java/io/staffos/query/time/TimeResolver.java) 展开主期和对比期。分段底表由 [BaseTables](../../backend/bi-engine/src/main/java/io/staffos/query/compile/BaseTables.java) 按实际区间选择，缺段不能少算。口径生效日期的提示本身不负责切表。
4. **先分支聚合，再对齐。** 引擎按数据集、时间字段、可加性和比较期等组织分支。多分支 `ctes` 用 `UNION ALL` 汇集各分支独立算好的列，再按共同维度和期间归并。此处 `MAX` 用于从各分支取出对应结果列，前提是同一键上每个指标列有唯一贡献。它无法修复分支内部已重复的原始行。
5. **最后处理输出。** 逐行筛选在各自聚合前生效，派生计算、汇总条件、排名和截取按查询结构处理。编译生成实际绑定与血缘。第 1 节的两个金额门槛应当在不同位置出现。

**时间为什么要等指标绑定后决定？** 同样问「有多少」，发生额和余额在时间上的含义不同。假设业务时钟为 2026 年 12 月 15 日，未另设经营窗口，普通交易合计默认取 12 月 1 至 15 日。「近 30 天」则取 11 月 15 日至 12 月 14 日，环比默认对照前一个等长周期。库存默认取截至业务今天、筛选和行权限下的最新有效快照日。流量和存量混问且没有共同期间时需要澄清。详见[默认时间与追问](question-time.md)。

### 5.2 对象问数增加了什么

[ObjectQuestion](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/ObjectQuestion.java) 支持从问句生成对象选择，也可以手工选择。[BusinessExplorer](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/BusinessExplorer.java) 预览时通过 [BusinessQuery](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/BusinessQuery.java) 构造计划、试编译并签发有时限的确认凭据。执行时核对会话、身份、范围，重新授权和规划，使用本次模型视图执行。返回前再核对版本、试点修订与数据批次。

- **多份事实。** 核实每份事实的时间、单位、日历、来源、编码空间和可用凭证，按共同维度对齐。只有支付、没有退款的一侧保留缺值。两个已发布总量之比不自动代表同一批订单的退款率。要算「上月支付的订单后来退了多少」，还需限定原订单群体和退款观察截止日。
- **历史归属。** [HistoricalProjection](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/HistoricalProjection.java) 和 [RelationBinding](../../backend/bi-engine/src/main/java/io/staffos/query/compile/RelationBinding.java) 处理有凭证的历史路径。门店 15 日转区，10 日支付按 `AT_EVENT` 归旧区，按 20 日 `AS_OF` 观察则可归新区。有效区间左闭右开。缺口、重叠、时间角色冲突或观察时点凭证不匹配都要处理。不能沿用当前组织架构倒推过去。
- **跨入口口径。** 普通指标没有显式指定版本时可能使用个人口径。对象路径构造 `MetricRef` 时显式传入 `m.defaultCaliber()`。因此同一人用两个入口看到差异时，第一步应比较实际口径 ID，再比较时间和分组。这是源码可见的差异条件，尚未在真实租户复现数值偏差。

常规对话中的多语言试点另有按已发布共同维度对齐两项可加总量的受限路径。不能因此推断任意多表计算都可以在聊天中自动执行。详见[跨事实与时态边界](nlq-p2-delivery.md)和[组合条件](nlq-p3-delivery.md)。

### 5.3 缓存、质量和结论各负责什么

| 机制 | 已有保护 | 仍需注意 |
| --- | --- | --- |
| 编译后查缓存 | 缓存键含查询指纹、提示、SQL 摘要、口径、权限指纹、模型版本、数据版本与取行策略。命中后给当前用户登记结果，重看时效和质量。普通最新快照查询会重新选日，显式只读缓存例外 | 上游静默改数且版本未变化时，普通缓存不能自行证明源数据仍一致 |
| 答案与追问 | [Answers](../../backend/bi-agent/src/main/java/io/staffos/agent/Answers.java) 分开处理原查询、实际采用周期和可复用帧。无法完整还原时限制续问。血缘依据编译绑定，隐藏无权查看的物理细节 | 展示前 20 行是默认预览策略，不能据此断言只有 20 个分组。排序、截断和总量要各自核对 |
| 数据质量 | 普通问数可以交付有权限看到的数值，同时给出质量信息。质量受阻时限制后续建议等自动行为。[Baseline](../../backend/bi-agent/src/main/java/io/staffos/agent/tool/Baseline.java) 检查对比依据 | 质量未覆盖、检查失败、数据确实为零、无记录、空值是不同状态。缺少基期时无法给出可靠涨跌结论 |
| 归因与报告 | `AgentService.propose` 组织计划与工具。[Reviews](../../backend/bi-agent/src/main/java/io/staffos/agent/Reviews.java) 将证据交给隔离的 [ReviewAgent](../../backend/bi-review/src/main/java/io/staffos/review/ReviewAgent.java)，结构检查另有开关 | 普通聚合答复不逐条经过这套归因审查。同期发生的事件也不能直接解释因果 |

更详细的实现见[语义编译](semantic-query-engine.md)、[字段血缘](field-lineage.md)、[回答可信性](w7-answer-trust.md)与[归因审查](agent-and-review.md)。

### 5.4 错误怎样反馈到下一次问数

[SemanticQueryDifference](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQueryDifference.java) 从修改前后的查询识别结构变化，避免保存原始问句和筛选字面值。用户还可以主动提交经确认的业务词纠正。[LearningService](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/LearningService.java) 等将反馈用于发现知识缺口，管理员检查正反例、回放、独立审核后才能改变受治理的推荐。一次点选只能说明当次选择，用户把「上月」改成「本月」也可能只是换了问题。把所有编辑直接当成训练答案会污染后续判断。详见[持续进化](continuous-learning.md)。

## 6. 哪些保护默认生效

下表依据 [application.yml](../../backend/bi-app/src/main/resources/application.yml)、[AgentConfig](../../backend/bi-app/src/main/java/io/staffos/app/config/AgentConfig.java)、[ModelingConfig](../../backend/bi-app/src/main/java/io/staffos/app/config/ModelingConfig.java) 和 [QueryPilots](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/QueryPilots.java)。部署变量、租户修订及具体请求可以改变行为。不能由仓库默认值推断某个环境正在使用的模式。

| 能力 | 代码默认值 | 对本轮答案的影响 |
| --- | --- | --- |
| 已进入执行链的语义绑定、行列权限、维度覆盖 | 执行时检查 | 不能靠模型输出跳过。各解析入口还有自己的条件检查 |
| 整库建模别名推断 `BI_MODELING_INFERENCE` | OFF | 规则建模仍工作。SHADOW 会真实调用和计费，但不写入候选 |
| 自动选表 `BI_DATASET_CHOICE` | SHADOW | 新增决策默认观察，仍有显式选表和既有解析。启用后才可采用其判定 |
| [业务词义](hint-governance.md)与[向量建议](vector-hints.md) | 词义建议默认 SHADOW，向量建议默认关闭 | 受审映射可以改变适用的澄清候选。向量检索另需端点及正反例配置 |
| 图谱辅助 `BI_GRAPH_ASSIST` | SHADOW | 观察候选变化。启用后只在适用澄清中影响选项 |
| 附加原句核对 `BI_QUERY_CHECK` | SHADOW | 默认记录差异。ACTIVE 对发现的问题或检查不可用给出澄清，未覆盖项仍依赖其他校验 |
| 多语言及组合问法、对象多事实、时态 | 新租户分别为 OFF、false、false | 前者观察模式做本地推演。后两项由租户独立控制，仍需权限、凭证和确认 |
| 外发已验证问句示例 `BI_LLM_EXAMPLE_TENANTS` | 空 | 本地已验证问句仍可命中。允许发送示例还需核实问句内容可外发 |
| 归因图谱与结构审查 | `BI_GRAPH_ATTRIBUTION` 和 `BI_REVIEW_STRUCTURE` 均为 SHADOW | 观察与正式判定分开。告警自动分析的结构核对有独立要求 |

因此，审核一个实际答案时，至少要知道运行版本、租户与角色、有效开关、走过的分支以及最终绑定。看到代码里有一个检查类，不能就此断言它阻止了本轮错误。

## 7. 我们对准确性究竟有多少证据

### 7.1 直接清点当前固定题集

本次静态读取 [questions.yaml](../../backend/bi-app/src/test/resources/eval/questions.yaml)，按存在的期望字段组合分组，共 **428 个不同题号**。下表各行互斥。该统计可以说明测试结构，不能给出当前版本通过率。

| 期望标注 | 题数 | 评分含义 |
| --- | ---: | --- |
| 仅 `answer` | 253 | 要求回答并核对查询 |
| 仅 `ask` | 133 | 应先澄清 |
| 仅 `route` | 19 | 核对计划或报告分流，部分另查时间窗 |
| 同时有 `answer` 和 `ask` | 14 | 允许直接答对或正确澄清 |
| 仅 `refuse` | 8 | 要求说明不能回答 |
| 同时有 `ask` 和 `refuse` | 1 | 当前评分分支优先检查澄清 |

有 42 题提供上文，其中 41 题只有一条上文，1 题有两条。397 题用默认 steward 身份，另外 19 题为 calendar、10 题为 east、2 题为 guest。这些分布只描述统一题集。仓库还有独立权限、对话、浏览器和陌生业务专项。

[Scorer](../../backend/bi-app/src/test/java/io/staffos/app/eval/Scorer.java) 的 `query` 比较指标、分组、筛选、实际日期、排名和计算等，指标与分组的基础比较采用集合。`hasFigures` 用返回行中是否存在非空指标值判断有没有给出数字。**如果指标、分组和条件都符合标注，但底表重复让 240 变成 360，单靠这套评分无法普遍发现。** 同样，执行了错误查询却只产生空结果，也需要另外记录是否错误发起取数。

[BindingAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/BindingAudit.java) 在陌生业务专项中增加来源、列和行多重集合核对，重复行会保留次数。[NluAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/NluAudit.java) 调用 [PlanVerifier](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/PlanVerifier.java) 比较独立提取的要求和候选计划。这些是可复用的评测能力。普通对话实时调用的是 `QuestionCheck` 等检查器。不能把离线核对能力当作每次在线回答都具有的保证。

### 7.2 旧成绩如何解读

[旧版评测记录第 3 节](nlq-architecture-and-generalization.md)在 `ee9c0a34` 报告固定规则 426/428、组合召回 428/428，差异集中于两道候选缺口。相同文档记录四个既有陌生业务库复测为 288/328，39 次应答未答，1 次错误执行。题型、领域和接触过的材料不同，两个比例不能直接相减。

这组记录能说明为什么要同时看漏答与错答。它不能回答当前版本对全新企业库有多准。随仓的[评测说明](question-evaluation.md)还保留早期 307 题历史口径，核对时以具体运行的提交、题集摘要和逐题结果为准。

## 8. 对照业界实践，下一步先改什么

下面区分外部资料描述的做法和针对本仓库的建议。各产品的执行引擎和权限模型不同，不能直接借用其准确率或上线门槛。

| 公开实践 | 本仓库已有基础 | 值得补上的一环 |
| --- | --- | --- |
| dbt MetricFlow 利用实体类型约束可走的关联路径，减少一对多扩行和多事实互相放大。[dbt 关联逻辑](https://docs.getdbt.com/docs/build/join-logic) | 表角色、粒度证据、共享维度与分支聚合 | 在发布预览中列出每个指标从原始记录到分组的路径和可能扩行的位置 |
| Looker 对称聚合利用唯一主键区分同额的不同订单，避免联接后重复累计。[Looker 对称聚合](https://docs.cloud.google.com/looker/docs/best-practices/understanding-symmetric-aggregates) | 主键复核、关系凭证和各事实先聚合 | 将同额不同单、部分复合键、重复目标和孤儿键作为每类关系的固定反例。不能用金额去重替代身份 |
| Power BI 为 AI 选择适用的语义模型子集，配合业务说明与人工验证的答案。[Microsoft 数据准备](https://learn.microsoft.com/en-us/power-bi/create-reports/copilot-prepare-data-ai-settings) | 有权限过滤、按需上下文包和已验证查询 | 增加经业务负责人确认的领域范围、容易混淆的指标对和使用限制，独立于数据访问权限 |
| Snowflake 评测时从语义视图临时移除被选为评测题的已验证查询，避免直接借用答案。[Cortex Analyst 评测](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst-evaluations) | 已验证问句精确命中、模型示例许可、独立新域材料 | 同一版本另跑一轮排除同题和近义题族的测试，记录本地命中与模型示例两个入口 |
| Databricks Genie 支持检查评测中运行的 SQL、结果、工具调用与最终回答。[Genie 评测与监控](https://docs.databricks.com/aws/en/genie-agents/monitor) | 已有诊断编号、执行阶段、问数事件与字段血缘 | 按一次问题串起选表、候选变化、原文条件、实际绑定和结果对照，限制证据可见范围 |
| Zhong 等通过多个测试数据库区分在单一数据库上碰巧等价的 SQL。[EMNLP 原论文](https://aclanthology.org/2020.emnlp-main.29/) | 固定查询评分、专项行集核对与编译快照 | 给同一语义题配置几份只改变一个数据条件的微型库，检验结果应变还是不变 |

### 8.1 第一批先让错误容易被发现

以下排序按错误可能影响的范围、能否被用户察觉以及现有代码的复用成本判断，属于工程建议，尚未实施。

**优先一，给代表性问题加独立数字答案。** 从第 1 节的门店业务开始，把同一题跑在正常、同额、重复店号、分批退款、边界值、缺失记录和受限角色数据上。参考结果由独立 SQL 或人工账本计算，不调用产品编译器。复用 `BindingAudit`，补齐排序、重复次数、列顺序、金额精度、空值和截断判断。先验证评测能识别四个故意写错的版本，再评价产品。任何一项未核对，都不能计作整题数字正确。

**优先二，记录每项要求到底核对到了哪里。** 复用 `QuestionCheck` 的判断、`QueryRequirements` 和离线 `PlanVerifier` 的比较能力，为时间角色、指标、身份、成员配对、逐行条件、汇总条件、单位、排序分别记录「已匹配、冲突、未覆盖」。要求必须从原文或已确认的上轮独立提取，再与候选及实际绑定比较。不要从候选反推用户需求。先按入口观察，统计误拦、漏拦和未覆盖，明确冲突才逐项扩大拦截。线上只记录必要的原因码和受控引用，避免把原始敏感值写入监控。

**优先三，发布和数据变化时复查关系。** 对高影响指标记录关联前后主键数、重复匹配数、未匹配数和可对账总量。拒绝把空样本当作通过。按批次变化、键结构变化、权限变化重验，优先使用已有冻结批次和发布包。经批准才扫描业务数据，无法完成时显示未知。即便总额相同也要检查分组，甲店多算与乙店少算可能刚好抵消。

### 8.2 第二批再提高陌生业务的可答率

**先定位漏答发生在哪一层。** 对相同新库保留四组运行。第一组是真正的自动建模首测。后三组用于诊断，同题复跑不计作新的首测。

| 组别 | 只改变什么 | 对结果的解释 |
| --- | --- | --- |
| A 自动起步 | 原库同步、选用合格草稿、统一审核发布，不补词、不指定表 | 衡量普通用户真正能完成多少任务 |
| B 人工模型 | 固定问句和身份，换成业务专家核实的模型 | B 成功而 A 失败，优先查字段、实体、口径与建模遗漏 |
| C 限定来源 | 在 A 的模型上只指定正确数据集 | C 成功说明选表或范围消歧值得检查，还需看候选差异 |
| D 直接提交参考 SemQ | 在可表达的模型上绕开语言解析，仍走编译与权限 | D 仍错则查口径、权限、时间、关联、编译或源数据。无法表达时单列 |

**补两项低成本的产品反馈。** 第一，在答案或诊断详情中并排展示口径来源、实际日期、身份键、是否有一侧缺数据、质量覆盖和截断状态。比较普通问数与对象问数时突出个人口径和默认口径差异。第二，对「实收、净收入、结算额」这类相近口径，只询问能改变数字的关键区别，例如「退款按退款发生月扣，还是追溯到原支付月扣？」点选后保留其他已确认条件。

**再比较模型方案。** 固定目录、数据、身份和题族，分别运行规则、规则加已验证查询、规则加模型、模型加受审示例。整库别名推断另做 OFF、SHADOW、ACTIVE 对照。先封存预测再关联参考答案，单列本地精确复用、模型示例命中和未见题族。若改模型只提高已见问句命中，却增加陌生业务错答，应保留原路径。

### 8.3 建议的验收表

| 要判断什么 | 分母与判据 |
| --- | --- |
| 交给用户的数字有多可靠 | 错误出数轮数 / 实际出数轮数，另报错误出数轮数 / 全部轮数。缺少参考的出数单列，报告已验证比例 |
| 该回答时是否答了 | 正确出数轮数 / 应出数轮数。澄清、超时、无依据的空结果不能用来提高这个比例 |
| 该停时能否停住 | 正确停止轮数 / 应停止轮数，同时统计越权、未确认或明确冲突时实际发起的业务取数，即使返回空集 |
| 连续任务是否完成 | 每一个必需步骤都正确的任务数 / 全部任务数。额外记录澄清次数、重复澄清和旧条件丢失 |
| 自动建模是否有实际收益 | 同域比较可用指标、危险关联建议、人工修订项、审核耗时与最终正确出数。只生成更多草稿不能算成功 |
| 改动是否值得启用 | 按领域、角色与输入路径报告原始计数、最差组、原正确题回退、P95 延迟和每个正确任务成本。没有分母时标未测 |

建议第一轮把越权、未确认执行、明确条件遗漏后仍出数以及已知扩行错误列为对应路径的暂停条件。已有回归、独立首测、修复后复测分别保留。零次观察错误只说明本次材料里没看到，不能外推为生产零风险。

---

**结论。** 当前架构值得保留的核心是受治理的语义模型、可检查的 SemQ 和权限约束下的确定性编译。下一轮最有价值的交付，是让团队拿到第 1 节这样的答案时，既能说明为什么应该是 240 元，也能用独立证据发现它什么时候变成了 360 元。先把这套核对贯穿建模、问数、追问和发布，再按实际漏答原因投入召回、词义和模型优化。
