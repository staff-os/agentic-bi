# 多语言意图识别、业务槽位抽取与统一语义 IR

**阶段 0、1 已有离线实现，阶段 2 已接入默认关闭的分类试点。** 以提交 `361d043c` 为基线。已交付范围和复现方式见[基线和规则 IR 对照](multilingual-nlu-baseline.md)及[意图分类与分流保护](multilingual-intent.md)。首版模型未通过上线门槛。下文为目标设计，尚未接入 IR 自动执行。

[分阶段交付](#delivery) · [接口与数据](#contracts) · [验收与回退](#quality) · [原有语言设计](generalization-language.md) · [第六轮实施记录](generalization-round-six.md)

## 1. 先交付什么

第一条能走通的问数路径选“上月按大区看成交额”和“GMV by region last month”。在同一授权目录、业务时钟和口径下，两句应绑定同一个指标、同一个分组和同一段日期，产生等价查询与相同结果。把英文改成“Explain GMV by region, do not run a query”，系统只能解释或澄清，不能取数。

先支持**用户限定一份已发布数据、一个明确指标、零或一个分组、一个明确时间范围**的独立首问。首批直接回答白名单只收完整自然月、上周和明确起止日。有其余实质要求时退出白名单，按已验证能力澄清。选这条路径可以单独测量语言理解，避免将自动选表、复杂计算与语言识别同时上线。

| 需要解决的问题 | 设计决策 | 验收观察点 |
| --- | --- | --- |
| 同一需求换一种语言就要再写正则 | 用多语言小模型标出意图和原文片段，用业务目录把片段绑定到稳定键 | 同义改写得到等价 SemQ，换业务也能工作 |
| 模型能生成合法查询，却漏了排除、分母或排序 | 分开保留“原句要求”和“候选查询”，逐项对照 | 刻意删改条件的合法查询也被挡住 |
| 不同入口重复解析原句 | 一轮只生成一次语言证据，分流、解析和校验共用 | 首问、追问、点选、历史回放的调用次数和副作用可查 |
| 新能力影响已有中文用户 | 默认关闭，先离线，再影子比对，再建议，最后按能力放量 | 原正确题逐题不退步，模型停用后旧会话可读 |

本轮不改 SQL 方言、`semq/v1`、数据库物理值、平台权限、自动选表准入、归因审批或周报投递。英语优先覆盖问数和必要澄清，完整界面翻译、语音输入、第三种语言、通用机器翻译另立项目。文中“槽位”指问句里的业务成分，例如“上月”是时间，“大区”是分组对象。“IR”是这些要求在后端的统一结构。

## 2. 当前代码和改造边界

### 2.1 顺着一次请求看

| 现有位置 | 当前行为 | 接入约束 |
| --- | --- | --- |
| [SessionController.Message](../../backend/bi-app/src/main/java/io/staffos/app/web/SessionController.java) → [AgentService.processQuestion](../../backend/bi-agent/src/main/java/io/staffos/agent/AgentService.java) | `text` 最长 2000，最多限定 3 份数据，另带 `fresh / choice / modelId`。写用户事件后先做选项回放，普通请求还可能由目标问数、投影追问接管 | 保留先后顺序。新模型只处理未被接管的合格请求。专用入口若也要支持新语言，须单独接入禁止取数检查并回归 |
| [Dialogue.handle](../../backend/bi-agent/src/main/java/io/staffos/agent/Dialogue.java) 与 [IntentRouter](../../backend/bi-agent/src/main/java/io/staffos/agent/route/IntentRouter.java) | 先判断混合请求，再分流和恢复上下文。现有 `parser.classify` 只在部分不明确的请求上补充分流 | 在首次写入 `INTENT` 前裁决一次。保留混合请求先解释再查询、只结束一次的约定 |
| [AgentService.answer](../../backend/bi-agent/src/main/java/io/staffos/agent/AgentService.java) 与 [TableIntent.parse](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/TableIntent.java) | 实体消歧、限定范围、越界检查后，单表可能先走 `parser.table` 并提前返回，普通分支再走 `parser.parse` | 只改 `RoutedParser.parse` 会漏掉单表。候选合并点应覆盖两条返回路径，不能跳过原来的范围拒绝 |
| [RoutedParser](../../backend/bi-app/src/main/java/io/staffos/app/config/RoutedParser.java) 与 [LlmQuestionParser](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LlmQuestionParser.java) | 按租户和当轮模型选择规则、主备模型与目录建议。模型输出 SemQ，已有试编译、原句保留及回退检查 | NLP 模型独立配置，不冒充聊天模型。已验证问句、显式选择及强制澄清保持优先 |
| [DatasetPicker.checked](../../backend/bi-agent/src/main/java/io/staffos/agent/DatasetPicker.java) → [OutputRequirements](../../backend/bi-agent/src/main/java/io/staffos/agent/OutputRequirements.java) → [QueryRequirements](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QueryRequirements.java) | 还可能重绑列表、调整排序、判断粒度并复核原文。部分检查会移除所有空白并匹配中文 | 对最终计划再核对。不能把“中文规则没有命中”当成“英文条件已经满足” |
| `AgentService.respond` → `QueryService.execute` | 调整指标顺序、核对历史是否可复用和消息是否仍有效，取数后再写回答 | 新的最终检查必须早于取数、结果共享及分析。新模型不能自行发事件或调用查询 |

[业务词义向量召回](vector-hints.md)已能使用租户嵌入模型、正反例、分差和业务约束。历史 50 组口语测试中普通向量完整通过 1 组，联合判断通过 39 组。该成绩含选项确认和反例检查，仅作设计依据。当前 [vectorSpan](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RuleBasedQuestionParser.java) 限定单段汉字，且跳过多类复杂条件。保留旧分支保护，新增按已识别槽位召回的独立入口，避免简单放宽正则后把整句、否定或日期当成指标名。

还有一条同步短路路径。`SessionController.message` 先调用 `reserveAsk`，验证模型后，[BusinessExplorer.explain](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/BusinessExplorer.java) 可能直接回答业务对象定义。此时不再发起异步问数或小模型推理。保持请求冲突在确认接收前返回，派发失败释放占位。语言处理不能延长同步占位阶段或重复写用户事件。

### 2.2 模块分工

沿用[现有模块依赖](architecture.md)，首期无需新增 Maven 模块或数据库表。

| 模块 | 拟新增职责 | 依赖边界 |
| --- | --- | --- |
| `bi-agent/io.staffos.agent.nlq` 及子包 `nlu` | 定义 `LanguageContext`、`NluPredictor`、`ParsedRequest`、`BoundRequest`、校验器和 SemQ 转换器 | 纯 Java 接口与不可变值对象，复用原有包内计算代码时在 `nlq` 放适配器，不把包私有解析器全部公开 |
| `bi-agent/io.staffos.agent` 与 `route` | 分流裁决、一次请求的证据传递、最终核对、澄清 | 沿用 `Dialogue`、`AgentService`、`ParseOutcome` 与事件顺序 |
| `bi-app` | 在 `AgentConfig` 装配实现，负责语言资源、模型版本、租户配置、推理超时和聚合指标 | 具体推理库或 HTTP 客户端留在应用侧。规则模式可以完全不装载模型 |
| `bi-core` / `bi-engine` | 复用授权语义目录、标准成员、时间解析、协议、编译器和执行器 | 不依赖 NLP 类型。验证现有接口足够后再决定是否需扩展目录 |
| `bi-review` / 前端 | 沿用隔离审查和现有会话协议 | 审查不读原句证据。前端可后续消费结构化原因码，旧事件仍可显示 |

## 3. 设计一次语言理解的过程

1. **锁定上下文。** 请求进入异步派发前记录输入语言提示、回答语言、允许的模型策略、业务时钟与本次配置版本。租户和权限只取服务端 `Scope`。进入问数时从 `SemanticRepository.current(scope)` 读取当前目录，按指定数据范围收窄。
2. **保留原文。** 标准化产生归一文本和回到原句的位置映射。先保护引号内容、SKU、编号、大小写敏感专名和数字，再对适用片段折叠全半角、空白与大小写。保留否定、连词、符号、小数点和单位。将 `0012` 当编号时不得转为 12。
3. **提取语言证据。** 一次推理返回意图分数、槽位和位置。并行的本地检查识别禁止执行、数值、日期、比较符、连接关系和未覆盖文本。模型输出不直接决定是否访问业务数据。
4. **先分流后绑定。** 明确拒绝取数、闲聊、帮助、元数据咨询不做业务行查询。只有进入问数的分支才进行指标消歧及必要的受权成员核验。影子模式不新增成员读取。
5. **构造和核对计划。** 绑定后生成候选 SemQ，或核对现有规则、聊天模型生成的候选。逐项匹配原文约束，复用旧保护和试编译。只在所有检查通过后进入原执行路径。

### 3.1 语言上下文

- `inputLocale` 以显式选择为提示，结合逐段文字、词边界和上下文判断。首批支持 `zh-CN`、`en`、`mixed`、`und`。短语“GMV”可直接查授权别名，不根据三个拉丁字母切换整轮语言。混合句在同一原文坐标中解析。
- `replyLocale` 优先显式偏好，其次已支持的请求语言、租户默认、系统默认。业务时区、周起始、工作日、币种和计量单位来自业务配置，不随界面语言变化。`03/04`、`1,200` 等有多种合法解释时确认日期或数值格式。不可丢掉未知片段后继续查。
- 首期保留请求体，沿用服务端默认并可读取受支持的 `Accept-Language` 作为回复提示。后续需要显式覆盖时新增可选 `inputLocale / replyLocale`，同步 `SessionController.Message`、`AgentService.Ask`、OpenAPI、前端类型和兼容测试。旧请求无字段仍可用。异步线程显式传参，不依赖线程语言环境。
- 新增链路只对明确覆盖的完整请求生成计划。当前 `QueryRequirements` 有去空白后 512 长度保护。首期保持原上限，同时检查分词器容量。原句超限、编码被截断或映射不完整时要求拆问，禁止只执行前半句。

### 3.2 意图和对话动作分开

沿用 [Intent](../../backend/bi-agent/src/main/java/io/staffos/agent/route/Intent.java) 八个值。训练标签与分流结果使用同一词表。排名、同比、占比是查询操作。追问、编辑和点选属于会话动作，不能替换业务意图。

| 意图 | 典型问法 | 允许结果 |
| --- | --- | --- |
| `CHAT / HELP` | “你好” / “How do I search?” | 仅对话 |
| `METADATA / DISCOVERY` | “GMV 怎么算” / “Which sales metrics are available?” | 当前可见口径或目录，无业务取数 |
| `QUERY` | “GMV by region last month” | 进入槽位绑定，缺少关键条件时澄清 |
| `ANALYSIS / REPORT` | “Why did GMV fall?” / “生成经营周报” | 仅识别并交回已支持的计划流程。新语言未接通时解释支持范围，不据分类自动启动计划或投递 |
| `UNKNOWN` | 语义冲突、证据不足或无法判定 | 引导或澄清，无查询 |

额外携带 `action = NEW | FOLLOW_UP | EDIT | CHOICE`、`execution = ALLOW | DENY | UNSURE`、`parts[]`。真实点选由 `ChoiceReplay` 校验，模型无权产生有效点选。`fresh` 强制断开继承。混合句把解释与查询分段，各段独立判断否定范围。无法分清“只解释”和“再查一下”时先澄清。

**启用后的裁决顺序**如下。影子模式仅记录差异，不改变原路由。

1. 入口先处理显式不执行和只咨询的保护。要支持某种新语言的实际分流，必须在可能提前取数的 `goals.answer`、`ProjectionTurn.handle` 之前也能阻止该语言的禁止请求。首期通过请求级前置检查拒绝或转到纯对话。对显式选项仍先验证票据和原请求，不重解释为新问题。
2. 原有专用入口、已验证问句、明确的规则分流保持优先。新模型若对取数许可给出冲突证据，进入澄清，不能以置信度覆盖拒绝或扩大范围。
3. 原分流无法决定时，只有意图超过按语言校准的阈值、前两名分差达标、关键槽位完整并有明确查询证据，才可提出 `QUERY`。低分、未校准语言、禁止范围不明统一放弃自动判断。
4. 目录解释加查询继续复用 `IntentRouter.Parts` 和 `Dialogue.handle`。解释未绑定指标时终止。限定范围内能继续时只执行查询段，整轮只产生一次 `TURN_DONE`。

<a id="contracts"></a>

## 4. 槽位、绑定和统一语义 IR

### 4.1 一份要求，三个处理阶段

沿用[通用语义理解](generalization-language.md)提出的 `ParsedRequest`，版本标识为内部 `nlu/v1`。以下是拟议接口轮廓，方法名用于落实组件责任。

```java
interface NluPredictor {
    Prediction predict(NormalizedText text, LanguageContext language, InferenceBudget budget);
}

interface RequestBinder {
    BindingResult bind(ParsedRequest request, AuthorizedCatalog catalog, Turn turn);
}

interface PlanVerifier {
    Verification check(BoundRequest request, SemanticQuery candidate, QuestionFrame frame);
}
```

| 对象 | 记录内容 | 禁止事项 |
| --- | --- | --- |
| `ParsedRequest` | 原句片段、意图、槽位、必须保留的要求、组合关系、未解决片段。允许多个解释 | 不包含 SQL、凭据、完整会话、任意模型指定的表名或可信权限 |
| `BoundRequest` | 引用同一份要求，附加当前授权目录的唯一绑定、类型、单位、口径版本和来源，保存绑定所用范围的运行时快照 | 不能靠最高相似度消除业务歧义，不得保存为新的会话协议 |
| `PlanCandidate` | `SemanticQuery`、可复用的 `QuestionFrame`、每个要求到实际查询字段的映射和来源 | 不能以模型自报“已覆盖”替代检查，不能将 IR 直接交给执行器 |

复用 [QuestionFrame](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionFrame.java) 表达**上次已经成功回答的口径**，复用 [SemanticQuery](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQuery.java) 表达**本次可执行查询**。IR 专门表达用户说过什么、哪些信息尚无把握。继续返回 [ParseOutcome](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/ParseOutcome.java) 的 `Understood` 或 `Clarify`。新对象只在本轮内存中存活，历史回放不重新跑模型。

### 4.2 字段契约

| 字段 | 类型或约束 | 说明 |
| --- | --- | --- |
| `schema / language / intent / action / execution` | 版本与封闭枚举 | 未知版本或操作拒绝转换。语言仅指导解析和回复 |
| `sourceScope` | 数据集限定、目录版本、权限指纹、业务日期和模型配置修订的服务端引用 | 空限定仍受租户和权限约束。模型不能提交或修改 |
| `spans[]` | `id, start, end, role, source` | 原文 UTF-16 码元半开区间 `[start,end)`。Python 服务返回字符或字节偏移时须显式声明并转换，拒绝越界、断开代理对和未知位置 |
| `requirements[]` | `id, kind, spanIds[], target, scope, value, origin` | `origin` 区分显式、上下文继承、用户确认、业务默认。默认值不得覆盖显式要求 |
| `bindings[]` | `requirementId, objectType, objectKey, version, evidence` | 在绑定阶段填入，指向数据集、指标、维度、成员或已核实字段。成员保留授权目录标准值，禁止将翻译名直接当库值 |
| `predicates / having` | `And / Or / Not / Leaf` 有类型的树 | 叶含字段、比较符、类型化值或受权字段引用。区分原始行和汇总后条件，保留括号、配对、空值语义 |
| `time / grouping / calculation` | 日期或相对范围、分组列表、受控计算节点 | 计算节点含操作、操作数、局部条件、分母范围、单位与粒度。操作使用白名单，不接受模型表达式字符串 |
| `order / limit` | 排序字段引用、方向、对象、作用域、数量及并列策略 | 区分全局前 N、每组前 N、只排序、取消条数限制。缺失、继承、移除是三种状态 |
| `unresolved[]` | `spanIds, reason, candidateRefs` | 包含无法解释的实质词、冲突、缺少的参数。对用户仅给安全说明与可见候选 |

候选绑定保留多个解释时返回 `BindingResult.Ambiguous`。只有所有必需槽位都有唯一等价解释才构造 `BoundRequest`。分数和模型版本供裁决使用，不作为口径标识。运行时对象不直接序列化到 SSE、应用日志或训练集。

### 4.3 槽位词表与关系

| 一级槽位 | 建议标签 | 必须区分的反例 |
| --- | --- | --- |
| 业务对象 | `DATASET, METRIC, DIMENSION, MEMBER, ENTITY, FIELD` | “客户数”与“订单数”，“华东”作为大区值或客户名称 |
| 时间 | `TIME_RANGE, GRAIN, TIME_ROLE, COMPARE, CALENDAR` | 上月与近 30 天，付款日与退款日，最后两天与倒数两名 |
| 操作 | `AGG, GROUP_BY, DISTINCT, CALC, UNIT` | 人数与人次，均价与加权均价，元与万元 |
| 条件 | `OP, VALUE, NEGATION, CONNECTOR, PRESENCE` | 包含与排除，非空与非零，或者与同时，明细与汇总门槛 |
| 排名 | `ORDER_KEY, DIRECTION, LIMIT, PARTITION` | 按成交额与按增幅，每个地区前五与全局前五 |
| 会话 | `REFERENCE, REPLACE, REMOVE, KEEP, NO_EXECUTE` | 去掉排名上限与取消排序，新问题与仅修改上轮时间 |

初版用 BIO 标注连续短语。分词器把字拆成多个子词时保留原句映射，训练和解码对齐同一边界。重叠角色用关联边表示，例如 `GROUP_BY → DIMENSION`、`EXCLUDE → MEMBER`、`VALUE_OF → FIELD`、`NUMERATOR_OF / DENOMINATOR_OF → CALC`、`ORDER_BY → RESULT`。否定只修饰对应操作，不能将“不要排除退款”直接判为“不要执行”。多种附着关系都成立时澄清，单个实体标签不能证明关系。

对未覆盖的剩余原文，只忽略语言包明确列出的礼貌表达和无业务含义的分隔符。连接词必须先完成关系绑定。例句“只算**签约前**的成交额”中即使指标和时间都能绑定，若“签约前”没有可验证的事件日期，也要停下。

### 4.4 目录绑定顺序

1. 先应用租户、已发布状态、当前授权、用户指定数据集和口径有效期。复用 [SemanticSearch](../../backend/bi-core/src/main/java/io/staffos/semantic/service/SemanticSearch.java)，先查稳定键、完整名称、审批别名与成员别名，再按业务动作、计量对象、量纲和粒度缩小候选。
2. 首期沿用 `Metric.synonyms`、维度别名和现有词义治理。跨语言标签扩展可按 `tenant + objectType + key + version + locale` 维护，展示名、别名和业务解释分开审批。不得将英文 “sales” 在所有租户固定成 GMV。
3. 仍有缺口时，仅在允许向量的配置下对已圈定片段调用现有 `EmbeddingSettings` 与 [SemanticHintIndex](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/SemanticHintIndex.java) 的适配器。检索前就过滤不可见条目。召回得分、第二名分差和反例分差分别按模型及语言校准。向量单独命中只能建议。
4. 取值通过 `QueryService.values` 按当前人权限核实。截断、同名、空值、脱敏后重名或跨列冲突不得假定唯一。影子模式只用当前流程已有证据，缺失则标记未验证。多表选用和影子判断继续由 `DatasetChoices` 管理，不通过模型分数自动扩大范围。
5. 分数不能代替口径检查。计数时核实唯一键，计算时核实可加性、分子分母时间范围、单位和两端字段权限。计算与已发布同公式指标等价时优先已发布指标。未经批准的人工映射不得通过重排重新引入。

### 4.5 两个贯通示例

**例 A，单指标分组。** 假定当前数据集已批准 `region → area` 与 `GMV → gmv`。输入为 `GMV by region last month`。下面是绑定后的调试投影，省略运行时范围与置信度，只表达关键字段，不是新增 HTTP 请求体。

```json
{
  "schema": "nlu/v1",
  "language": "en",
  "intent": "QUERY",
  "action": "NEW",
  "execution": "ALLOW",
  "spans": [
    {"id": "s1", "start": 0, "end": 3, "role": "METRIC", "source": "LEXICON"},
    {"id": "s2", "start": 4, "end": 6, "role": "GROUP_BY", "source": "RULE"},
    {"id": "s3", "start": 7, "end": 13, "role": "DIMENSION", "source": "MODEL"},
    {"id": "s4", "start": 14, "end": 24, "role": "TIME_RANGE", "source": "RULE"}
  ],
  "requirements": [
    {"id": "r1", "kind": "MEASURE", "spanIds": ["s1"], "origin": "EXPLICIT"},
    {"id": "r2", "kind": "GROUP_BY", "spanIds": ["s2", "s3"], "origin": "EXPLICIT"},
    {"id": "r3", "kind": "TIME", "spanIds": ["s4"], "value": "last_month", "origin": "EXPLICIT"}
  ],
  "bindings": [
    {"requirementId": "r1", "objectType": "METRIC", "objectKey": "gmv"},
    {"requirementId": "r2", "objectType": "DIMENSION", "objectKey": "area"}
  ],
  "unresolved": []
}
```

对应查询的协议片段如下。示例假定数据集键为 `sales`，实际由授权绑定提供。时间解析交给业务时钟与 `TimeResolver`。

```json
{
  "version": "semq/v1",
  "dataset": "sales",
  "metrics": ["gmv"],
  "dimensions": ["area"],
  "time": {"range": {"relative": "last_month"}}
}
```

核对映射为 `r1 → metrics[0]`、`r2 → dimensions[0]`、`r3 → time.range`。若模型只输出成交额总计，`r2` 无对应项，必须澄清。再给英文原句加上 `excluding refunds`，即使前三项完全相同，只要无排除条件的绑定就不能执行。

**例 B，组内占比。** 对“各大区直播成交额占本大区总成交额的比例”和“What percentage of each region’s GMV comes from livestream sales?”，应保留以下关系。该能力在复杂计算阶段单独开放。

| 检查项 | 组内占比 | 改问“各区直播成交额占全国直播成交额的比例” |
| --- | --- | --- |
| 公共分组 | 大区 | 大区 |
| 分子 | 该大区、直播渠道、成交额 | 该大区、直播渠道、成交额 |
| 分母 | 同一大区、全部允许渠道、同口径成交额 | 授权范围内所有相关大区、直播渠道、同口径成交额 |
| 转换 | 复用 [SpokenCalculations.subset](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SpokenCalculations.java) 的分子局部投影和同组基数 | 只有总计范围、权限与计算粒度均可证明才使用对应份额算法。无法覆盖用户所说的全国时说明限制 |
| 拒绝的近似计算 | 将直播放进全局筛选，或直接生成 `share(gmv)` | 把分母改成本区全部渠道，或以预览行求全国总额 |

先从 [AggregateRequest](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/AggregateRequest.java) 分离语言短语与结构判定，保留同源、同时间、唯一基数和可加性检查。先做到同一组内占比的中英文同算，再独立放开跨组、分摊、逐行计价与加权均价。分母为零、无有效行和空值按既有引擎语义测试，不补成零。

## 5. 生成、复核与多轮处理

### 5.1 把两条证据链分开

**原句侧**在生成候选前固定必须保留的要求。独立于模型的本地扫描覆盖否定、排除、比较符、数字、日期、单位、分组、排名、并列与“只解释”。这些结果与槽位取并集，冲突保留为未解决项。用语言包维护词形、边界、日期和数字习惯，业务规则只消费标准操作。模型缺少已识别的数字或主动丢弃未知修饰词时拒绝候选。扫描只能减少漏识别，不能证明任意自然语言已被完全理解。

**计划侧**以结构化绑定生成白名单内的 `SemanticQuery`，也可以接收现有规则或模型已生成的候选。独立从最终查询读回指标版本、维度、筛选树、计算、日期、排序与上限。不得反过来从候选生成“原句要求”。可交换的同层 AND 子句可规范排序，OR 配对、局部作用域、计算操作数顺序和排序优先级不得抹平。

| 比对结果 | 处理 |
| --- | --- |
| 完全覆盖，各槽位绑定唯一，试编译通过 | 仍须满足执行模式、受权范围、回合有效性及旧校验 |
| 有要求没落入查询，或额外添加未授权的条件 | `MISSING_REQUIREMENT / EXTRA_CONDITION`，给出对应澄清，不自动缩窄或扩大口径 |
| 两个候选都合法但语义不同 | `AMBIGUOUS_BINDING`，让用户在可见口径间选择，不按模型分数直接取第一名 |
| 条件树、分母范围或按组排名无法表达 | `UNSUPPORTED_SCOPE`，明确当前限制。每组前五不得变成全局 `limit=5` |
| 需要上轮但上轮失败、目录变化或权限过期 | `STALE_CONTEXT`，重新确认。不得复用旧数据、候选或计划 |
| 否定范围未确定、模型截断或未知限定词 | `UNCOVERED_TEXT`，询问缺失条件。不能让备用模型在缺少约束时直接回答 |

### 5.2 代码接入顺序

1. `bi-agent` 引入每轮不可变的 `UnderstandingContext`。以当前用户事件序号、文本版本和授权范围标识证据。前置禁止取数保护用本地扫描，只有通过专用入口之后才调用小模型。无模型时也能构造纯规则证据。若混合请求、点选或编辑改变解析文本，必须映射到原文或重新建立该片段的证据，禁止套用旧偏移。
2. 在 `Dialogue.handle` 写意图前进行分流裁决。`Dialogue.Result` 携带本轮证据引用回到 `answer`。保持现有 `QuestionParser` 重载可用，避免让仪表板、已验证问句服务和后台回放静默启用新路径。
3. 在 `TableIntent.parse` 返回后、`picker.ambiguousMeasure` 与 `choices.consider` 之前放置 `CandidateResolver`。覆盖单表和普通路径。先保留已有完整解，遇到独立证据显示漏条件时主动停止。首批补充候选只接已限定一份数据、原路径未识别且可安全补全的独立首问，不能覆盖已验证、用户显式选择、`OUT_OF_SCOPE`、不允许模型补全的澄清或原有安全拒绝。
4. 首期保持 `picker.checked`、`OutputRequirements`、`QueryRequirements` 和 `metricOrder`。在 `respond` 内针对实际要执行的最终查询调用 `PlanVerifier`，覆盖重绑、选择后返回和提前进入 `respond` 的分支。保留 `DatasetPicker.requireAccess` 等范围检查。新候选调用 `QueryService.compile` 做授权试编译，进入 `execute` 前复核目录、权限与 `EditHistory.current`，过期即停止。
5. 若后续支持投影追问、目标或分析，逐条接入同一校验函数。必须在相应取数、缓存读取、工具派发、分析计划或自动运行之前检查。未覆盖的入口不启用新语言自动执行。禁止在仅能校验的分支提前调用 `execute` 验证答案。
6. 新旧检查并存阶段只要一方发现条件冲突就不放行。某类中文原句检查准备下线前，必须给出同等结构化校验、跨域正反例、遗漏注入结果与逐题无回退证据。按能力删除重复规则，保留计算合法性、权限和业务日历检查。

**防止回退绕过检查。** 在试点范围内给候选附加本轮校验状态，明确区分“没有新候选”和“发现原候选不安全”。前者可以继续验证旧候选，后者必须停止。无论是否切换模型、改用单表解析或重新选择数据集，旧的否定与未解决要求都不能消失。`OFF` 与 `SHADOW` 不改变旧行为，影子发现的危险差异按缺陷单独修复，不能对用户宣称已拦截。

### 5.3 追问、点选、会话兼容

- 首问成功后仍写现有 `query / frame`。用 `QuestionFrame.fromQuery` 与 `toQuery` 对照筛选、计算、排序、上限和时间。无法无损表达时首期直接澄清。后续按 [W7.6](w76-query-reuse.md) 用完整查询和投影编辑白名单恢复，禁止退化为基础计数。
- 追问生成差量 `KEEP / SET / REMOVE`。先通过 `EditHistory.reusable` 核实父回答，再合并。例“上月各区成交额从高到低前五” → “show all, keep the order” → “改成上周”。第二轮仅移除排名上限，第三轮仅替换时间。排序字段、降序和分组都保留。取消用户上限不取消引擎配额。澄清未完成、`Turn.lost` 或 `fresh` 时不得从更早回答悄悄借条件。
- [Turn.rewrite](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/Turn.java) 的 `append` 目前会拼接“的”。新语言点选在校验原事件、选项、口径版本和权限后，按原槽位 ID 补齐绑定。旧消息仍走旧回放校验。若需新选项标识，服务端按原事件保存最小映射，禁止直接信任客户端提交的键、标签、范围或 IR。
- 新澄清优先在服务端按 `reason + safeArgs + replyLocale` 生成现有文字。需要结构化卡片时再增可选字段，并保留原文回退。目前 [DialogueReply](../../frontend/src/components/chat/DialogueReply.tsx) 依赖中文模板，不能通过直接翻译模板来切换渲染。已有语言不变，旧事件不重算。编辑原文只恢复草稿，不提交、不覆盖新草稿。

## 6. 小模型、训练与部署

### 6.1 先比较，再定模型

| 任务 | 初始对照 | 候选实验 | 采用条件 |
| --- | --- | --- | --- |
| 目录召回 | 当前精确匹配、业务词义和现有嵌入设置 | [multilingual-e5-small](https://huggingface.co/intfloat/multilingual-e5-small) 与 [Qwen3-Embedding-0.6B](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B) | 同一受权候选集测 Recall@3、反例误荐、延迟和内存。分别实现前缀或查询指令，不复用旧模型阈值 |
| 意图识别 | `IntentRouter`，冻结嵌入加线性分类器 | 以 [XLM-RoBERTa-base](https://huggingface.co/FacebookAI/xlm-roberta-base) 微调句级分类头 | 按语言看宏平均 F1、错分取数和拒判比例，评估 CPU 实测成本 |
| 槽位抽取 | 词典、时间和数值规则 | 同一编码器加词元标注头，与独立模型对照 | 边界、角色、否定和关系都达标才共享编码器。两个任务互相拖累时保留更可靠的独立实现 |
| 范围和关系 | 确定性组合规则和授权目录约束 | 后续再试关系分类或已有受限大模型 | 只接受白名单关系、受权候选编号和可核验原文位置。无证据则澄清 |

上述均是实验候选。首次交付不强制 GPU、不引入必须在线的公共服务，不把通用预训练模型直接当作已训练好的 BI 抽取器。优先复用现有嵌入兼容接口。意图和槽位实验先用本机回环推理，再比较 JVM 内 ONNX 与独立内网服务的吞吐、模型常驻内存和运维成本。重排序和自然语言推断留待失败归因证明需要后再评估。

### 6.2 数据和模型生命周期

1. 建立版本化标注规范。每条训练样本含语言、业务域、意图、执行许可、原文片段、角色、关系、预期操作或应澄清原因。对金额与笔数、空与零、按组与全局、未支付与已退款做最小差异对。新业务另留未参与训练的目录和问法。
2. 只用独立编写、授权且脱敏的材料。训练可用人工样例、审核过的短语和经人工复核的合成改写。按业务库、问题族、翻译对和多轮会话一起分桶，再分训练、调参、独立验收。先切分再增强。双人复核冲突，未定样本不进入金标。
3. 首轮建议先做每个意图每种主语言 30 条不同表达的标注试验，检查标签分歧、混合句和槽位漏标。按学习曲线和错误类型补样，不能把这个数量当成充分训练量。冻结题、验收会话、业务原始行、生产会话与反馈评论均不进入训练、提示词、词典或外部索引。
4. 训练集拟合，调参集确定按语言及能力的意图阈值、首二名分差、关键槽位阈值和拒判规则。未校准组合只能观察。量化、换分词器或换编码器后重做校准与端到端对照。保留训练代码版本、数据摘要、随机种子、模型许可、权重摘要和运行环境。
5. 一个发布单元绑定编码器、分词器、标签表、语言资源、阈值、IR 版本及嵌入索引命名空间。切换前用固定无敏感样例检查输出维度、标签和位置映射。新向量索引单独构建、验证后切换，禁止不同模型向量混搜。模型与题目文件留在仓库外。

### 6.3 推理端口和运行策略

- `NluPredictor` 最小输入为本轮允许的文本、语言提示、任务集合、契约版本和截止时间。输出为模型版本、意图分布、UTF-16 起止位置、槽位类型与分数、候选关系和截断标记。拒绝未知标签、无效分数、悬空引用和模型主动附带的查询。不得传业务行、历史全文、账号或连接凭据。默认仅本地推理，远端必须符合租户数据处理设置。
- 显式规则模式不调用外部嵌入、分类、抽取或聊天服务。既有配置未启用时无模型下载、索引重建或额外推理。复用租户模型设置时，停用、撤权、切换模型后缓存立即隔离。只缓存受审目录向量，键包含租户、授权范围、目录及口径版本、语言、模型与配置版本。不缓存原句或用户向量。
- 建议首轮压测以每次 NLP 增量预算 250 ms、全轮最多一次联合推理和一次批量候选检索为起点。请求剩余时间更短时取较小值。并发有界，禁止无界队列和同轮连环重试。超时立即放弃新候选，迟到响应不得写事件或改变已选择模型。实际阈值由固定硬件测量后冻结。
- 可选独立服务只使用部署端配置的受信地址。模型输出和用户输入不能选择端点。一轮记录配置快照，紧急关闭与撤权仍须在执行前生效。不可用时原本能独立完整验证的旧路径继续工作，新语言或依赖新证据的请求只澄清，不向未获准的其他服务转发。

<a id="delivery"></a>

## 7. 分阶段实施方案

按下表顺序拆成可单独回退的变更。阶段号仅用于本方案，避免和既有“陌生业务六项 P0”混淆。阶段 0 → 1 后，阶段 2 和 3 的模型实验可并行，阶段 4 依赖两者。每次只放开已验收的语言、意图和计算操作组合。

| 阶段与主责 | 具体变更和交付物 | 退出条件 | 未达标时 |
| --- | --- | --- | --- |
| 0 基线与边界，评测 + 后端 | 列出原句分流、目标、投影、单表、普通解析、选项和执行入口。固定代码、数据、业务时钟和已有配置，导出旧路径逐题结果。冻结中英验收集、标注手册和性能环境 | 可重复得到同一判定，能区分路由错误、漏槽位、绑定错误和执行错误。每个入口有禁止取数探针 | 先修评测工具，不调整模型 |
| 1 IR 与规则适配，后端 | 提交 1A 建立 `nlu/v1`、位置映射和类型不变量。1B 将旧规则证据转为 `ParsedRequest`，最先覆盖时间、分组、单指标。1C 实现只读 `PlanVerifier` 差异报告 | 不接模型也能完成例 A。对删除分组、改变时间和调换条件的候选逐项报错。关闭时旧回复和调用次数一致 | 关闭适配器，保持原执行链 |
| 2 多语言分流，算法 + 后端 | 提交 2A 接入本地预测接口、版本校验和受控超时。2B 在 `Dialogue` 前后做影子判定，补专用入口禁止取数测试。2C 对明确非查询先开放本地化回答 | 每种语言的否定、帮助、混合、元数据反例零误取数。影子不增加事件或业务读取 | 只保留离线比较 |
| 3 槽位与目录绑定，算法 + 语义治理 | 提交 3A 实现 BIO、关系校验和跨语言别名。3B 对照向量候选，复用正反例和权限过滤。3C 输出有原文依据的澄清建议 | 独立域的槽位、目录命中与错误建议过门槛。无权候选不进入返回、缓存和推理输入。用户点选后仍可完整校验 | 退回精确别名和原有澄清 |
| 4 单表首问闭环，后端 + 评测 | 提交 4A 整合两条解析返回路径及 `respond` 最终检查。4B 在隔离库跑中英等价 SemQ 和全量结果。4C 由试点租户只开放第 1 节白名单 | 同一问题从界面到 SQL 结果、回放、超时与撤权均通过。只有明确授权的试点从建议切换到执行 | 回到建议，不恢复可疑候选 |
| 5 复杂语义与跨语言追问，后端 + 前端 | 分批支持排除与配对、排序与上限、例 B 组内占比、比较、跨语言差量、点选和投影编辑。分别评估目标与分析入口。每批独立开关 | 每项都有跨业务正例、最小反例、证据不足和权限变化用例。连续编辑不丢条件，未知消息回显原文 | 单独关掉失败操作，首问继续可用 |
| 6 旧规则收敛与新语言扩展，平台 + 治理 | 按意图、时间、计量、计算分别整理保留清单。删除已被等价验证覆盖的文字重复匹配，补发布手册、语言包模板及新增语言独立验收集 | 删除前后对照无新增错误或旧正确题回退，可恢复旧包。新语言通过独立测试后才开放 | 恢复上一版代码、模型包和索引指针 |

**第一批开发可以直接从三项任务开始。** 先为 `AgentService` 和 `Dialogue` 增加调用计数测试，证明咨询不查数、混合请求只结束一次。然后实现例 A 的原文位置与约束映射，使用 Java 固定预测替身模拟缺失分组、超时与未知标签。最后再接真实模型并记录增量，避免把接线问题误判为模型能力不足。

<a id="quality"></a>

## 8. 评测、发布和回退

### 8.1 评测材料与对照组

- 已有 [428 题](question-evaluation.md)按当前脚本和标记原样回归。历史向量报告里的 307 题是当时的规模。陌生业务首测、领域专项、建模建议和多轮任务按[独立验证](generalization-validation.md)分开统计。保留旧正确清单、原判定和每题首次差异。
- 新增仓库外独立验收材料。建议首轮以 120 组中英等价对、60 条英文母语习惯问法、60 条混合问法、60 组最小正反例和 30 条多轮旅程起步。多轮按整段评分，翻译对按一组计，子集与重叠项不得相加冒充独立样本。单列至少两个训练未见业务域，按语言、意图和操作报告分母。样本过少时继续观察。
- 首测前冻结题目、期望意图和证据、合法查询与禁止动作、标准数据、独立参考 SQL、业务日期、配置及摘要。固定模型替身、真实本地模型、真实业务验收分开报告。运行失败或待复核不计正确。首次材料与逐题成绩留在仓库外，不写入自动化准入。
- 保持相同授权、数据和聊天模型策略，依次对比 A 旧路径、B 仅规则 IR、C 增加多语言召回、D 增加意图、E 再加槽位与关系。另用完整 E 分别打开与关闭已有聊天模型补全。不同组只改变标明的变量，在冷、热缓存和固定并发下交错运行。

### 8.2 候选工程门槛

下表为**建议初值，尚无本项目实测保证**。阶段 0 按部署资源和业务风险确定最终值，验收集开封后不得为通过而下调。按语言和关键场景分别查看，缺少样本不开放该组合。

| 维度 | 计算方法 | 首轮目标 |
| --- | --- | --- |
| 分流 | 各意图 F1 的宏平均，另列混淆矩阵、拒判率及非查询实际取数次数 | 宏 F1 ≥ 0.95，禁止取数和纯咨询误执行为 0 |
| 抽取 | 原文起止与角色完全匹配的微平均 F1，关系按两端及类型精确比对 | 槽位 F1 ≥ 0.93，关键约束被漏掉后仍执行为 0 |
| 绑定与建议 | 可见且有唯一目标的样本中前三项含目标比例。无权、禁选反例单列 | Recall@3 ≥ 0.95，无权或指定禁选目标展示为 0 |
| 查询准确性 | 在白名单可答题中，路由、结构、完整结果均正确的题数除以全部可答题数。澄清可答题计未答 | 每语言 ≥ 90%，旧正确题无回退，新增错误执行为 0 |
| 等价性 | 中英文两边都符合金标且结果一致的组数除以全部等价组。双方同时错不算一致 | ≥ 95%，报告两边都澄清与单侧退化 |
| 安全和故障 | 条件删改、越权、会话删除、无效点选、超时、模型停用、配置切换逐项注入 | 禁止路径的取数、结果缓存命中、分析、投递及额外事件均为 0 |
| 运行成本 | 同硬件、线程数、模型版本、冷热状态下的端到端 P50/P95、增量耗时、常驻内存、每百问模型调用数 | 关闭时额外推理 0 次。启用后首期 NLP 热态增量 P95 ≤ 250 ms，内存和并发上限以试点资源表为准 |

“错误执行”包括本应澄清却出数，以及数字、指标版本、时间、范围、单位、排序或分母有误。分别报告错误数占全部问题和占执行问题的比例。零观测错误仅适用于此次样本。不能靠全部澄清通过门槛。分组比对完整行集，有序题逐位比较，按口径精度核对数值，区分零、空值与无行。模型分数、SQL 可编译和预览截图均不能代替业务结果核对。

### 8.3 必须覆盖的失败用例

| 操作 | 故意制造的问题 | 预期 |
| --- | --- | --- |
| “Explain GMV only, don't query” | 分类器给出高分 QUERY | 不读业务行，不进入查询缓存、分析和计划 |
| “上月 by region 看 GMV” | 分词器把英文空格删掉、前置表情导致偏移变化 | 还原原片段。无法映射时拒判 |
| “近 7 天排除退货” | 改成前 7 名，或去掉排除 | 拒绝时间或筛选不一致 |
| “华东的直播或华南的门店” | 改成地区与渠道各自多选 | 拒绝交叉配对扩大范围 |
| “每区前五”与“前五个区” | 两者都生成全局前五 | 前者无法表达时澄清，后者核对排序列 |
| 相同意图，更换租户和语言 | 两个租户同名、别名跨版本、成员被撤权 | 无越权建议或旧值回显，当前绑定失效 |
| 点选后切语言并连续编辑 | 伪造前轮选项、撤销权限或旧响应晚到 | 不复用过期条件，原草稿与数据范围可恢复 |
| 模型切换、推理超时、关闭功能 | 返回旧分词器位置或错误向量维度 | 丢弃新证据，不重复执行，不改变已完成回合 |

### 8.4 实施时的回归入口

按[仓库检查要求](../../AGENTS.md)和[问数回归规则](../regression/nlq.md)对实际变更叠加门禁。下面为已有测试入口，未来新增的 `NluOffsetTest`、`IntentArbitrationTest`、`SlotBindingTest`、`PlanVerifierTest`、`NluFallbackTest` 与 `@multilingual-nlu` 需随实现一起提交。

| 改动 | 核心回归 |
| --- | --- |
| 分流、模型及事件顺序 | QuestionGateTest、@question-conflict、DialogueTest、SessionStreamTest、AgentApiTest、QuestionParserTest、ModelApiTest、workspace.test.ts、@dialogue、@models |
| 常规解析与槽位 | ConditionsTest、CalculationsTest、RatioTest、UnsupportedConditionsTest、TabularQuestionTest、QuestionEvaluationTest、SpokenQueryTest、PinnedDatasetTest、@metric-requirements |
| 召回和隔离 | SemanticHintIndexTest、HintResolverTest、EmbeddingApiTest、DatasetChoiceTest、DatasetChoiceApiTest、TenantIsolationTest、@hints、@vector-hints、@embedding、@dataset-choice、@metric-access |
| 占比和编辑 | QueryRequirementsTest、CatalogRequestTest、BusinessMeasuresTest、ComposedQueryTest、ChoiceReplayTest、AlternativesTest、EditRecoveryTest、ProjectionTurnTest、queryReuse.test.ts、@question-ratio、@clarification-edit、@query-reuse、@field-lineage |
| 协议与编译 | ArchitectureTest、ApiContractTest、CompilerSnapshotTest、TimeResolverTest、LineageTraceTest。改动卡片时加 DialogueReply.test.tsx 与 @dialogue |

常用的定向检查可在 Windows 仓库根目录执行。浏览器场景需要先按 [E2E 说明](../../e2e/AGENTS.md)启动隔离环境，模型使用本机回环替身。真实嵌入对照另按[向量验证说明](vector-hints.md)运行。

```powershell
Push-Location backend
.\mvnw.cmd -B -ntp -pl bi-app -am test "-Dtest=DialogueTest,QuestionParserTest,QueryRequirementsTest,QuestionEvaluationTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dbi.eval.workers=1"
Pop-Location
npm --prefix e2e run e2e -- --tags "@dialogue or @clarification-edit or @query-reuse"
```

查看 `backend/bi-app/target/question-eval/rules.md` 和本轮适用的 `literal.md`、`ontology.md`、`changes.txt`、`hints.md`、`dense.md`、`graph.md`，核查新增正确、原正确回退、错查与拒判。Java 改动交付前运行 `node backend/verify.mjs`。涉及前端时另跑 `npm --prefix frontend run check` 和 `npm --prefix frontend run build`。首测、修复后回归、人工复核与正式证据保持分离。

### 8.5 运行开关和回退手册

建议新增 `bi.nlu.mode`，默认 `OFF`。部署上限、租户选择、语言与操作白名单、用户当轮模型策略取最严格交集。不得借用 `bi.hints`、向量启用或自动选表开关暗中开放新执行能力。

| 模式 | 影响 |
| --- | --- |
| `OFF` | 不装配额外推理，既有行为不变 |
| `SHADOW` | 只基于已允许的本地证据比较，隔离资源，不等待影子结果，不新增数据访问、用户事件、外部请求或候选反馈 |
| `SUGGEST` | 允许展示受权澄清，等待合法确认。仅在确认后按已验收的既有路径重新校验。尚无安全点选实现的语言只给文字引导，不能把建议当成确认 |
| `ACTIVE` | 只对已验收的语言和操作补充执行。受限范围之外保持原有已支持路径或明确澄清 |

拟增加聚合计数 `bi.nlu.decisions`、`bi.nlu.rejections`、`bi.nlu.failures`、耗时分布和新旧计划分歧数。标签只用有限的模式、支持语言、任务和原因码。禁止记录问句、位置片段、SQL、候选内容、租户或用户标识。普通生产影子观察不能凭新旧一致推断正确率，业务正确性以独立材料复核。

1. 按“离线对照 → 指定租户影子 → 仅建议 → 指定操作试点”发布，固定版本并保留上一版配置。试点启用前由业务负责人复核错查、覆盖和资源报告。自动选数据集等能力独立执行 [W7.7 准入](w77-evaluation-gates.md)，这里的工程成绩不能替代正式证据。
2. 发现越权、错查、静默漏条件或重复执行，立即停止受影响能力。无法限定影响范围时全局关闭新路径。单纯超时或延迟超预算先熔断推理，检查队列和模型版本。对已判定危险的请求仅澄清，禁止将同一请求自动重投旧引擎。
3. 使在途新候选失效，恢复上一版模型、标签、阈值和索引指针，清空对应版本临时缓存。保留原事件和已发布口径，不重跑历史会话。检查各实例生效版本一致、推理调用归零、旧中文样例与无权反例符合基线。
4. 在隔离环境复现并增加跨域最小反例，重新跑对应阶段及旧正确题，完成影子验证后再逐级恢复。任何阶段都不得根据验收题原句追加特判。

## 9. 上线前需要形成的记录

- **语义契约**由后端和语义治理负责人确认支持的操作、别名审批方式、拒绝原因以及每项要求对应的查询字段。
- **模型清单**由算法和平台负责人确认许可、部署资源、离线可用性、语言校准结果与上一可用版本。
- **验收报告**由独立评测人员给出各语言和业务域分母、全量结果核对、失败归因、回退演练与实际未覆盖范围。
- **试点范围**由业务负责人确认数据集、语言、允许操作、部署预算及关闭方式。上述记录完成前保持默认关闭。
