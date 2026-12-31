# 大模型结构化语义意图解析与确定性证据核验

## 1. 重构背景与根因

在 67 测试环境的陌生业务端到端独立盲测（3 个新业务域、6 份自动建模发布数据集、45 项任务、50 轮问数）中，自动建模结构（数据集 6/6、指标 30、跨表关联 6/6）已经基本正确，但问数首测仅答对 22.2%（实际取数 25.0%、正确澄清 0/6）。根因定位如下：

1. **规则引擎未识别词误拦模型输出**：`LlmQuestionParser` 先运行 `RuleBasedQuestionParser`，并在模型返回后强行调用 `rules.checkedCompletion()` 核对规则是否认出了每个词，导致业务背景前缀（如数据集领域修饰词）、边界说明词和英文问句触发“没有识别到「X」”，大量正确模型结果被丢弃。
2. **正则多语言与组合条件拦截器短路模型**：`Dialogue.languageQuery` 在调用模型前由 `ConditionalQueries` / `MultilingualQueries` 拦截，一旦正则匹配失败返回 `Clarify` 即直接结束，模型从未被调用。
3. **自由文本备注列污染前置实体猜词**：`EntityLookup` 在解析前全库扫描 `remarks`/`备注` 等自由文本列做局部子串匹配，导致跨领域误报“是指备注「…」吗？”。
4. **意图路由与上下文打包局限**：`IntentRouter` 去标点后将“是什么？列出…”误判为 `METADATA`，口语时间与英文疑问句缺少数据信号；`SemanticQueryContextPacker` 在超过 20 个指标时截断为 15 个且缺少按数据集分组、单行数值筛选字段、跨事实共享维度与低基数授权样例值。

## 2. 新架构：大模型生成结构化意图 + 确定性证据与安全核验

启用大模型时（`QuestionParser.usesModel(scope, modelId) == true`），解析链路改为**大模型优先生成结构化意图，确定性程序逐项核验证据与安全边界**；未启用模型或显式选择 `rules` 时完整保留原有确定性规则路径。

```
用户问题
  ├─► IntentRouter / Dialogue（修复多子句“是什么？列出…”与中英文数据信号；启用模型时正则 Clarify 不短路模型）
  ├─► VerifiedQuery 精确命中（已验证问句直接放行）
  ├─► IntentCatalogContext（按数据集分组渲染授权指标、维度、单行数值筛选字段、跨事实共享维度与非敏感低基数授权样例值）
  ├─► LlmQuestionParser（生成严格 JSON 的 SemanticIntent：EXECUTABLE / CLARIFY / UNSUPPORTED，绝不输出 SQL）
  ├─► SemanticIntentVerifier + IntentFilterBinder（确定性证据核验 + 单次带错修复）
  │     ├─ 租户与目录权限校验（SemanticSearch.queryable / visible、字段密级）
  │     ├─ 维度实体值定向授权核验（静态取值 + QueryService.values，多命中澄清、虚构值拒判修复、自由文本备注不盲猜）
  │     ├─ 单行数值筛选（Extra.RowLimit）与分组汇总门槛（Threshold/having）分离绑定及十进制单位换算
  │     ├─ 跨事实安全检查（同源同域、可加 SUM、唯一非敏感共享维度、缺侧自动留空）
  │     ├─ 时间防幻觉（无时间信号禁止补 range、追问未提时间禁止改期、保留自然截断周期）
  │     ├─ 澄清/不支持安全收敛（剔除 SQL 片段、仅展示当前权限可见候选）
  │     └─ FilterConflict 检查 + QueryService.compile 试编译 + QuestionFrame 无损回放检查
  └─► SemanticCompiler → QueryService.execute（行列权限下推、脱敏与 SQL 绑定参数执行）
```

## 3. 核心组件分工

| 组件 | 职责 | 安全与兼容边界 |
| --- | --- | --- |
| [SemanticIntent](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SemanticIntent.java) | 不可变结构化语义意图模型与 JSON 解析器 | 无 `status` 字段时返回空，向后兼容旧版纯 `semq/v1` 及 `{"change":"..."}` 替身 |
| [IntentCatalogContext](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/IntentCatalogContext.java) | 按数据集分组构造授权目录证据与跨事实共享维度映射 | 严格 `forTenant`、密级 >= 2 绝不采样原值、自由文本备注列不采样 |
| [SemanticIntentVerifier](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SemanticIntentVerifier.java) | 指标/维度/时间/跨事实/排序/门槛/编译与回放总控校验 | 严禁模型编造时间、跨越权限或输出 SQL |
| [IntentFilterBinder](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/IntentFilterBinder.java) | 维度成员授权核验与单条记录数值筛选绑定 | 支持精确值/别名/受控简称核验与单位换算，冲突与虚构值拒绝 |
| [LlmQuestionParser](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LlmQuestionParser.java) | 单轮与多轮结构化意图生成及 1 次带错修复 | 保留已验证问句、宽泛评价护栏与规则回退 |
| [EntityLookup](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/EntityLookup.java) / [AgentService](../../backend/bi-agent/src/main/java/io/staffos/agent/AgentService.java) | 跳过自由文本备注列盲猜；启用模型时前置模糊实体澄清与旧规则选表不覆盖模型决策 | 规则模式保持原有行为不变 |

## 4. 验证门禁

修改结构化语义意图解析、目录证据打包或核验逻辑时，回归 `SemanticIntentParsingTest`、`QuestionParserTest`、`FollowUpTest`、`DialogueTest`、`SemanticQueryContextPackerTest`、`LanguagePackTest`、`ModelApiTest`、`TabularQuestionTest` 及全量 `node backend/verify.mjs`；陌生业务效果以真实数据库自动建模 + 真实大模型原题回归与全新独立盲测分开报告。
