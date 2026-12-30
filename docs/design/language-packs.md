# 问数语言包与扩展方法

在已有语法里增加别名标记、分组词、时间词、比较词和名词变形，改[语言资源目录](../../backend/bi-core/src/main/resources/io/staffos/language)即可。业务字段、别名和计量口径依然要通过语义模型发布。语言包解决“这句话在表达什么”，语义目录决定“这个用户能访问什么、可以怎样计算”。

## 1. 一次增加一种语言

以新增意大利语的最小实验为例。先在 [languages.txt](../../backend/bi-core/src/main/resources/io/staffos/language/languages.txt) 末尾另起一行加入 `it`，在同级新建 `it/`。下面四个文件构成一个可复验的例子。它们只展示有限语法，未作为生产意大利语支持发布。

**it/gloss.json** 声明业务别名标记和受保护的短语。

```json
{
  "script.spaced": ["latin"],
  "declaration": ["sinonimo", "sinonimi"],
  "reserved.protected": ["segreto"]
}
```

**it/query.json** 使用已有的查询、分组、排除和禁止取数语义。

```json
{
  "request.prefix": ["mostra"],
  "group.by": ["per"],
  "filter.exclude": ["escludi"],
  "stop": ["non eseguire"]
}
```

**it/time.json** 将日历用语映射到已有时间语义。

```json
{
  "period.yesterday": ["ieri"],
  "period.last_week": ["la settimana scorsa"]
}
```

**it/catalog.json** 给同一名词的词形一个共同标识。

```json
{
  "form.negozio": ["negozio", "negozi"]
}
```

用同一测试时钟、同一权限和已发布的 GMV、area 比较 `Mostra GMV per area ieri` 和 `Show GMV by area yesterday`。应逐项比较指标、分组、昨天的起止日期和实际各组数值。加上 `Non eseguire` 之后不得取数。列注释 `结算费用（元）；sinonimi: costo netto` 可给出备选词义，含受保护词的声明应整组拒绝。新语言测试还应覆盖未知片段、否定、同名冲突和用户无权访问的字段。

这些资源随 bi-core 进入应用包，按模块首次使用时加载并缓存。修改后重新构建和启动实例。没有增加在线热更新、远程词库或者自动翻译服务。生产资源包含中文、英文、日文、西班牙文和法文的不同功能子集，`und` 保存语言无关符号和受控单位。不同语言的覆盖范围取决于已提供的资源及语法。

## 2. 一个词应放在哪里

| 改动 | 资源模块 | 消费方 |
| --- | --- | --- |
| 别名声明、书写系统、保留词、技术缩写 | gloss | BusinessGloss、AliasPolicy、FieldPhrases |
| 列名、表角色、指标类型、单位、快照 | modeling、naming、measures | ModelConcepts、FieldNames、MetricIdeas、ColumnComment |
| 目录名词变体、操作词、受保护属性 | catalog、gloss | LanguageCatalog |
| 提问、排序、分组、改问、否定 | query、time | MultilingualQueries、LanguageWindow、LanguageRequest、EditHistory |
| 多成员筛选、单笔与汇总门槛、分母 | conditions、rates | ConditionalQueries、ConditionalMembers、ConditionalLimits、UnitRateRequirement |
| 历史关系与对象运算 | objects，复用 query、time | ObjectGrammar、ObjectQuestion |
| 现有口语、路由、单表、问句核对与治理 | spoken、dialogue、edit、request、requirements、table、routing、governance | 对应入口的命名词组和结构模板 |
| 记录、角色与口语连接词 | roles、discourse | RecordLanguage、Leftover |
| 关联角色、时间有效期词素、联系动作日期 | relations、modeling | RelationFinder、EntityIdentity、ColumnEvidence |
| 比较词、倍率、计量与单表词义复核 | comparison、conditions、units、rates、paraphrase | NumericComparison、MetricQuantity、TableEvidence |
| 可见目录名词后缀与计数简称 | concepts | TermVectors |

本地推荐的同义关系来自提问人可用的目录。相同计数简称指向多个指标时不加权。单表弱同义词只用于复核已提议的列。维度成员的排除含义使用模型中的可选字段 `excludedBy` 声明。具体边界见[规则审查](nlq-audit.md)。

选择已有语义键。比如 `compare.gte` 对应“大于等于”，不能把“超过”收进去。代码读取 `meaning("compare", text)` 得到运算语义，执行层按语义码编译。新业务自己的金额名、渠道名、枚举值及旧题原句不能写入通用语言包。

## 3. 实现和安全边界

- [LanguageResources](../../backend/bi-core/src/main/java/io/staffos/language/LanguageResources.java) 只读取已注册目录中的 UTF-8 JSON。每个键只能声明一次，值是非空字符串数组。拒绝重复键、尾随内容、空标签、控制字符或超出限制的文件。禁止在词条中编写正则规则。
- [Vocabulary](../../backend/bi-core/src/main/java/io/staffos/language/Vocabulary.java) 提供合并视图和指定语言视图。词组按清单顺序合并去重，语义反查进行 Unicode 规范化和大小写、空白规整。相同语义轴出现一词多义时报告冲突，未命中不猜测。受控代码层才可定义新的时间算法、计量换算、聚合规则或权限行为。
- 使用 `is`、`terms` 和 `meaning` 处理集合判断、名称和语义映射。只有组装语法时使用 `rx`、`words` 或 `pattern`。它们逐条转义字面量，长词优先，避免词条改写捕获组。既有语法通过 `alternatives` 和 `expand` 保留顺序，例如 Java 语法模板 `^({{filter.edit}})(.+)$`。模板只能来自程序，不能把用户输入作为模板或正则。
- [WordBoundary](../../backend/bi-core/src/main/java/io/staffos/language/WordBoundary.java) 按书写系统处理边界，避免命中拉丁词的一部分，同时允许汉字、假名与业务键直接相邻。日历中的日号和滚动窗口可能共用字形，不能把任意“数字 + 日”当作滚动时间信号。
- 若新语言需要此前没有的语序、格变化、数词解析或日历算法，应新增受测试的结构解析能力。不得把含控制逻辑的语言脚本塞入 JSON，也不得给每种语言复制一份完整问数流程。业务名翻译质量、权限和发布凭证分别核实。

## 4. 验证与维护

运行 `node backend/verify.mjs --clean`。其中 [VocabularyTest](../../backend/bi-core/src/test/java/io/staffos/language/VocabularyTest.java) 覆盖资源错误、冲突、转义、边界和缓存。 [LanguagePackTest](../../backend/bi-app/src/test/java/io/staffos/app/LanguagePackTest.java) 核对资源注册、模板引用和源码中的长词表。建模、问数、组合条件与对象确认各有场景测试。

新增语言先用隔离身份核对同义问法的 SemQ 及执行结果，检查拒绝、未知条件和时间边界。回归已有中文日期、各语种否定和跨语编辑。分别观察关闭、观察、生效三种模式。测试脚本和冻结的独立业务材料继续按原有验收规范隔离。
