# 业务词义建议与四组对照评测

在问数缺少明确指标时提供只读的业务词义与组合召回建议，并在相同评测框架下对比四套方案（原版 / 简单词典 / 词表本体 / 组合召回）。接入向量语义后的增量对照见 [向量与本体联合验证](vector-hints.md)，租户级概念审批与回滚见 [业务概念治理](hint-governance.md)，反馈驱动的候选沉淀见 [持续进化](continuous-learning.md)。

## 怎么试

开发环境使用 [application-dev.yml](../../backend/bi-app/src/main/resources/application-dev.yml) 中的演示租户 t1 和五个指标。开发配置默认启用。可在[召回设置与效果](hint-governance.md)核对当前租户模式，以同时有交易和供应域权限的演示用户新建会话。

- 询问“上周各渠道退货情况”或“上周各渠道退给顾客多少钱”。先看到退款金额和按发起退款日统计的说明。点选后查询上周，按渠道分组。系统只把业务词片段替换成用户确认的指标。
- 另开会话问“上周退货占比情况”。系统会询问比较范围，不给出金额按钮。
- 问“仓库里还剩多少货”。可见期末库存的用户得到件数和快照口径提示。无权限者不给出该提示。

| 模式 | 行为 |
| --- | --- |
| OFF | 不使用业务词义建议 |
| SHADOW（通用部署默认） | 按原逻辑回答，在本地对比候选，仅统计模式、决策状态和选项是否变化 |
| ACTIVE | 在符合条件时展示建议。自动化浏览器测试使用此模式 |

正式环境没有默认词表。受控配置位于 `bi.hints.entries`，每条绑定租户、域、目标指标、量纲、词组、来源、口径 ID 和安全说明。配置随服务启动加载。说明会展示给有权用户，配置审查时不要写表名、个人信息或 SQL。关闭可直接切回 OFF 并重启各节点。影子统计 `bi.hints.decisions` 和 `bi.hints.failures` 不记录原话、用户标识或指标名。选项变化不等于质量提升。

## 运行边界

1. [RoutedParser](../../backend/bi-app/src/main/java/io/staffos/app/config/RoutedParser.java) 保留已验证问句、明确选择、已有直答和非 append 澄清。仅无上轮答案上下文的普通问数尝试新建议。多轮、分析计划、指标检索页和 MCP 的独立检索不走这个重排。模型直接回答的请求没有经过本机制。
2. [Discovery](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/Discovery.java) 保留原有可见目录和降级策略。[HintResolver](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/HintResolver.java) 在当前数据集范围内校验租户、可查询性、域、单位、口径与状态。词义失效、未命中或内部失败时沿用原候选。先匹配配置中的字面词组。未命中且存在获准的 `topic` 时才尝试组合召回。没有足够线索时仍可能由旧路径返回无关候选。
3. 在归一化匹配后检查数量、金额、单数、比率、多主题及残余条件。原规则解析器确认替换不会吞掉日期、维度、筛选或未知条件。按匹配长度和指标 ID 稳定排序，最多尝试八次，最多展示四项。每项先在当前模型和权限下重走点选解析、只读试编译。无法覆盖要求时请用户补充，无按钮时前端仍展示具体原因。
4. 将建议呈现为已有的 replace 选项。用户确认后走原有 AgentService 及查询权限校验。读配置不授权取数。P0 没有签名选择 ID 和版本化发布，过期点选仍按现有协议重新解析，无法保证期间同名指标未发生业务变更。

## 复现

在 `backend` 下，用 Java 21 和仓库 Maven Wrapper 执行。默认不启用部署模型测试。

```powershell
.\mvnw.cmd -pl bi-app -am test "-Dtest=HintResolverTest,QuestionEvaluationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

在 `e2e` 下，使用本次构建的 jar 和前端 dist 运行 `npm run e2e -- --tags @hints`。如果已有旧产物，先设置 `E2E_FORCE_BUILD=1`。场景覆盖深浅主题、没有确认不取数、点选、保留分组、占比冲突和控制台错误。

[QuestionEvaluationTest](../../backend/bi-app/src/test/java/io/staffos/app/eval/QuestionEvaluationTest.java) 固定 H2 日期 2026-12-15。四个方案使用同一模型、角色、数据范围和问数服务，禁用远程图和向量索引。原版使用原候选。简单词典在同一份词表内取最长匹配，按可见性过滤，允许点选替换，未加业务约束。词表本体使用 ACTIVE 并移除主题，组合召回使用 ACTIVE 和相同词表加业务主题。测试通过新会话提交问题，用服务端实际选项、原问题和原限定范围确认。核对执行的结构化查询，不用生成的说明文字代替。

| `bi-app/target/question-eval/` 下的文件 | 读法 |
| --- | --- |
| `rules.md`、`baseline.md` | 默认影子输出和关闭建议时的原始基线，对应统一 [307 题](question-evaluation.md)（305/307 正确，错误执行 0/307） |
| `dictionary.md`、`literal.md`、`ontology.md` | 简单词典、词表本体和组合召回的全量 307 题评测（均 307/307 正确，错误执行 0/307） |
| `changes.txt` | 原版与本体的得分或回复类型有变化的题号 |
| `hints.md` | 140 组正反例与配置摘要、四组计数、成对改善与退化、逐题原因和预热交错的建议分支 P95 |

## 组合召回机制（`BusinessIntent`）

当配置的字面短语未命中且租户词条声明了获准的业务主题（`topic`）时，[BusinessIntent](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/BusinessIntent.java) 对残余中文片段提取**业务主题**（`TRADE` / `REFUND` / `STOCK` / `CONVERSION`）与**计量单位**（`AMOUNT` / `ITEMS` / `ORDERS` / `RATE`），组合匹配候选指标，再由 `HintResolver` 执行租户、域、单位、口径与只读试编译复核。无法匹配或出现量纲冲突时只给澄清提示，不自动执行查询。

## 实验口径与 140 组题集

`QuestionEvaluationTest#compareHints` 通过 `HintCases.load()` 加载全部 **140 组**冻结正反例：
- [hint-groups.txt](../../backend/bi-app/src/test/resources/eval/hint-groups.txt)：80 组（`dev` 开发组 40 组 + `reserve` 保留组 40 组），覆盖五个演示指标、限定数据集、用户角色、时间、维度、筛选和量纲冲突。
- [hint-transfer.txt](../../backend/bi-app/src/test/resources/eval/hint-transfer.txt)：15 组迁移测试（其中 10 组为词表外 `transfer-oov`）。
- [hint-novel.txt](../../backend/bi-app/src/test/resources/eval/hint-novel.txt)：30 组词表外新说法，验证 `BusinessIntent` 动作与单位组合召回。
- [hint-holdout.txt](../../backend/bi-app/src/test/resources/eval/hint-holdout.txt)：15 组留出测试集，独立核对泛化与反例拦截。

每组正例要求目标在前三位，按实际选项确认后查询必须与标注一致；反例要求留在澄清且所有选项中都没有指定禁选指标。三者全部通过才计整组通过。正例直接答对仍未满足点选流程，按整组失败记录；反例直接执行保守计为违反标注。

## 当前四组对照基线（140 组）

在合入对话分流（见 [问数对话分流](dialogue-routing.md)）后，`dev03/04/08/19/35/36` 与 `reserve27/35/36` 共 9 组反例路由至 `dialogue` 对话引导（不执行取数），不再进入指标澄清分支。当前在全部 140 组正反例与 307 题回归集上的对照表现：

| 评测范围 | 原版 | 简单词典 | 词表本体 | 组合召回 |
| --- | ---: | ---: | ---: | ---: |
| 统一 307 题正确 | 305/307 | 307/307 | 307/307 | 307/307 |
| 统一 307 题错误执行 | 0/307 | 0/307 | 0/307 | 0/307 |
| 140 组正反例完整通过 | 0/140 | — | — | 120/140 |

详细分项（`dev`、`reserve`、`transfer`、`transfer-oov`、`novel`、`holdout`）以每次运行 `QuestionEvaluationTest#compareHints` 生成的 `backend/bi-app/target/question-eval/hints.md` 为准。

### 已知边界与风险

- 开发组 `dev27`、`dev31` 的“订单量”包含正式别名“单量”，会直接执行合法的指标查询；其中 `dev31` 反例“各大区的订单量占比”直接执行分组占比，按冻结标准计一次违反标注。
- 词表与组合规则无法覆盖所有口语表达（如“原路退回去多少钱”“手头还有几件现货”），需结合受控的向量语义召回（见 [向量与本体联合评测](vector-hints.md)）或通过 [概念治理](hint-governance.md) 持续补充。
- 生产环境建议先以 `SHADOW` 模式评估，并结合 [独立盲测流程](business-blind-validation.md) 验证真实企业语料后再决定是否切换为 `ACTIVE`。另见 [自动建模](auto-modeling.md)。
