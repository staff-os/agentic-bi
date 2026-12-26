# 智析 BI 主线能力盘点与缺口依据

复核日期为 2026-12-26，基线为 [main · d9e426a](https://github.com/staff-os/agentic-bi/commit/d9e426a23cc3e8abea9cd869685b1a62c483b05c)。本文件回答“为什么要排这些工作”，[产品路线图](product-roadmap.md)回答“先做什么、做到什么算完成”。

复核了设计、主要后端和前端路径、已有回归记录，并用已有测试服响应在本地调用前端转换函数。没有重新部署、运行全部测试或模拟客户生产环境。“未见完整实现”表示在本次检查的模型、协议、入口和测试中未找到端到端交付证据。这里不把方案、接口存在或单项测试通过等同于业务验收。

## 1. 对原计划的修订

| 原计划 | 当前判断 | 对下一期的影响 |
| --- | --- | --- |
| W0–W2 正确性、租户和时间计算 | 主体已交付。具体日期归因、跨指标相除、比例变化、连续变化可用。部分早期缺陷描述是历史记录 | 保留回归。不要把“能算比例”理解为“能解释比例为什么变” |
| W3 陌生业务 | 自动选择、限定数据、行级条件、明细追问、口语计算已有实现。复杂嵌套条件、宽目录、临时计算的连续追问仍受限 | 优先解决转用和上下文丢失。W3-6 与 W7.5 使用一套独立验收流程 |
| W4 权限 | 有期限授权、按数据集控制导出、导出标记、限制性行规则、OIDC 组映射 | 敏感导出的逐次审批、离职同步和嵌入会话治理另计 |
| W5 主动分析 | 自动归因、独立审查、个人异常处理与恢复、逐层定位、日周月报告已有 | 协作转派、期限、复查与业务目标驱动巡检另计。真实告警回放仍需核实 |
| W6 接入与 BI | 外部快照分页与增量、时效、质量检查、看板下钻、交叉表、计算图表可用 | Oracle 属于真实环境待验证；更大文件、附件、更多图表按需求排 |
| W7.1–W7.2 | 质量检查版本、实际覆盖和自动结论策略已有 | 扩展到新查询类型和组合任务，验证缓存、撤权和数据回补 |
| W7.3 | 有历史依据和有条件的重算 | 重算、原样复现、按最新数据重新发起是三种行为。多步骤、对象路径和无日期范围需分别解释 |
| W7.4 | 具备月度控制数核对与复核 | 需在真实冻结报表上签认；复杂指标、多个币种、跨节点查看和按差异跟进可分期 |
| W7.5 | 练习评测、正式证据、观察、管理员确认和回退已有基础 | 合成题提供工程验收，独立业务准入、真实告警评估未取得充分证据 |
| W8.1–W8.2 | 已有对象、事件、属性、关系治理，元数据建议、草稿与显式查询 | 继续补受控自然语言路径、稳定公式模板与行业词义，避免重复建设对象目录 |
| W8.3–W8.4 | 已有同源历史关系、共同粒度校验、发布包、效果统计与恢复草稿 | 多对象自由追问、过期复检、跨环境迁移及真实发布改善证据仍需推进 |
| W9–W11 | 有预测、计划执行、告警、导出、限流和身份集成等基础 | 经营目标管理、目标差距解释、多人协作和企业运行控制是新增工作，按依赖拆分 |

## 2. 最高优先级问题：跨入口会改变计算含义

### 2.1 复现与影响

一个“平均处理时间”的回答可以引用记录计数作为基础指标，再通过 `projection.operation = average` 指定处理时间列。只读取基础指标标识时，会从“平均几分钟”变成“多少条”。这两种计算都可能成功返回数字。

| 环节 | 核验结果 | 风险与处置 |
| --- | --- | --- |
| 后端计算 | [SemanticQuery](../../backend/bi-engine/src/main/java/io/staffos/query/protocol/SemanticQuery.java) 带可选投影，[ProjectedMeasure](../../backend/bi-engine/src/main/java/io/staffos/query/compile/ProjectedMeasure.java) 绑定临时均值或条件子集 | 下游必须识别完整结构。基础指标相同不代表计算相同 |
| 回答和追问 | [Answers](../../backend/bi-agent/src/main/java/io/staffos/agent/Answers.java) 对投影保留查询，但返回空条件卡和建议并提前结束，不保存普通问数帧 | 避免错误继承，但用户不能像普通指标一样连续修改分组或时间。先明确提示，再设计可无损还原的帧 |
| 转告警 | [EventCard](../../frontend/src/components/EventCard.tsx) 在有告警权限且通过 `canAlertOn` 时提供入口。[alertFromAnswer](../../frontend/src/lib/alertFromAnswer.ts) 按指标数量判断，读取基础指标，对 derived 有提示，对 projection 缺少同等处理 | 单指标均值会生成记录数草稿。第一步禁用不能表达的口径，不能只提醒时间变化。长期支持时须连同阈值单位及周期重算 |
| 看板编辑 | [dashboard.ts](../../frontend/src/lib/dashboard.ts) 的前端 `SemanticQuery` 未声明投影。普通组件经 `widgetToForm` 和 `formToWidget` 从指标键重建查询。[WidgetDialog](../../frontend/src/components/dashboard/WidgetDialog.tsx) 使用这两个函数 | 均值可能被静默改为条数，条件占比的两项同名基础指标会被判重复。绝对日期或全部记录可能改为上周。先只读保留，允许编辑时验证完整往返 |
| 历史依据 | [AnswerEvidence](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/AnswerEvidence.java) 要求单条查询、可验证血缘和已解析日期；[SemanticCompiler](../../backend/bi-engine/src/main/java/io/staffos/query/compile/SemanticCompiler.java) 对全部记录不返回固定日期 | 无日期状态查询不能直接套用固定日期回放。要区分“此刻重新查状态”与“还原当时状态”，没有状态快照不得声称已还原 |

本次在本地将已保存的服务器查询对象交给上述前端函数。告警使用最小模拟目录，另对单维筛选场景补入相应维度；看板使用普通表格组件、不带分析台计算字段。确认了转换行为，未向真实用户发送告警，未将样例写入共享看板。表单往返结果不能直接推断所有入口都允许落库，也不能把它统计为实际用户事故。

### 2.2 最小回归矩阵

| 输入 | 执行动作 | 应保持的约束 |
| --- | --- | --- |
| 单指标均值，样本含空值和零 | 转告警、修改标题、换日期、重开草稿 | 保留同一数值列、AVG 和单位；表达不了时拒绝转换 |
| 部分金额占总额 | 编辑、保存、重载、导出 | 分子条件不移入全局筛选，两个基础引用不误合并；零分母不显示 0% |
| 一次返回均值和合计 | 换图、排序、追问 | 两列顺序和各自口径不变，未知要求不能被丢弃 |
| 明确日期或全部记录状态 | 转定期检查、恢复版本、重算 | 不默认改成上周。需要换周期时列出差异，要求用户明确选择 |
| 多对象、角色变化、数据更新 | 复查依据、复用链接、订阅投递 | 原有引用只作依据，按当前权限重新授权；无权不得显示缓存或旧明细 |

建议比较规范化查询和实际结果两层。比较项包括数据集及版本、指标与投影、分子分母过滤、维度、日期角色、分组粒度、排序和行数限制。仅比较数字会漏掉自然顺序恰好正确、两组金额恰好相同等问题。测试应覆盖前端转换、服务端重读和浏览器实际保存。

## 3. 其他关键限制及其代码依据

### 问数、建模与持续进化

- [DatasetPicker](../../backend/bi-agent/src/main/java/io/staffos/agent/DatasetPicker.java) 的口语补充在可见数据集超过 18 份时跳过；普通候选机制仍可工作。[SpokenQuery](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SpokenQuery.java) 的日期首问有长度限制。试点若只用几张表，会低估大目录下的澄清量。
- [SpokenCalculations](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SpokenCalculations.java) 与 [SpokenMetrics](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SpokenMetrics.java) 使用目录、单位、中文词汇和业务词干。已有技术路线可以迁移到不同数据集，但同名指标、多个状态列、一个词对应多种分母仍需业务定义。优先把稳定口径沉淀到受治理的指标，临时计算保留明确边界。
- [OntologyAdvice](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyAdvice.java) 已覆盖对象、属性、事件、关系、指标和概念建议。[自动建模](auto-modeling.md)仍要求人工核实币种、过滤、唯一性和历史归属。优先提高建议证据质量、冲突解释和采纳后的回归覆盖，不能把“能生成草稿”计为“能可靠发布”。
- [持续进化](continuous-learning.md)已有信号、候选、治理和评测隔离。下一步建议将重复澄清、口径纠正和发布影响关联到同一业务任务，保留最少必要的脱敏标识。只有明确授权的短语可以生成提案，不把练习问句、评论或业务行导入学习环节。

### 业务对象、计算与复核

- [BusinessQuery.Selection](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/BusinessQuery.java) 接受最多 3 份数据、5 个度量、单个分组键、单个筛选键、一个关系引用和最多十年的日期区间。对象定义解释与显式关联查询分开。不能据此承诺任意多跳、多条件的自然语言探索。
- [OntologyReleases](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyReleases.java) 和 [W8 操作指南](w8-business-ontology.md)规定数据凭证有效期、固定批次及失效规则。当前重要缺口是多份资产到期后的持续运维、重新校验成本及对下游任务的影响说明。跨源与未经验证的一对多事实直连继续关闭。
- [OntologyEffect](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyEffect.java) 区分实际版本、权限组与复核。以发布前后各 14 个完整业务日为窗口，小样本隐藏。验收会话排除在效果统计之外，不能把回归题结果当成线上改善。
- [财务对账](w7-answer-trust.md)以同单位、可按月求和的指标为当前入口。[ReconciliationTasks](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/ReconciliationTasks.java)的明细只在执行节点短期保留。多节点场景要验证访问其他节点时是否仍能复核，优先考虑受控重取或显式路由，避免长期存储明细。
- [质量覆盖](data-freshness.md)以已配置检查及实际范围为准。目标、实绩与对象关系分别标明业务日期和覆盖。缺控制数、凭证过期、未检查、检查失败不能合并成一个“可信分”。

### 经营分析与协作

- [Unsupported.inPlan](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/Unsupported.java) 会拒绝临时计算、数值阈值、行条件、工作日或节假日、同节日同比以及部分复杂条件。[LayeredDrillTool](../../backend/bi-agent/src/main/java/io/staffos/agent/tool/LayeredDrillTool.java) 最多三层。已有发布指标构成分析、变化拆解和图谱线索，不能替代通用比率贡献核算。
- 比率归因先固定可复算的方法。例如两期均有有效分母时，先替换分子再替换分母可将差异写为 `(N1-N0)/D0 + N1×(1/D1-1/D0)`。该分配取决于替换顺序。建议展示约定或采用两种顺序的平均，并由独立审查重算。分组结构变化另行设计，不能直接把各组百分点相加。
- [SeriesAnalytics](../../backend/bi-domain/src/main/java/io/staffos/analysis/SeriesAnalytics.java) 已有时序预测与选模回测。后续重点是用当时可见的数据和目标版本回测，揭示补录和计划调整的影响。[MCP](intelligence.md) 中的归因计划仍需确认，不能把计划生成扩展为默认外部写入。
- [AlertIncident](../../backend/bi-domain/src/main/java/io/staffos/monitor/AlertIncident.java) 与[订阅告警](subscriptions-alerts.md)已有个人处理和恢复状态。协作任务应引用异常并独立授权、保留状态历史。异常恢复不代表任务完成，任务关闭也不应制造恢复事件。

### 企业运行治理

- [ExportAccess](../../backend/bi-engine/src/main/java/io/staffos/query/acl/ExportAccess.java) 已有导出准入。增加审批时，要保证审批只收紧权限，不能用审批单覆盖当前密级、行过滤或导出权限。
- [ResourceLimits](../../backend/bi-app/src/main/java/io/staffos/governance/limits/ResourceLimits.java) 已有查询行数、预览、超时、每用户请求和单计划并发配置。缺口是租户级共享预算、排队与成本归属，不能用单次查询的上限代替整个多步任务的上限。
- [部署说明](container-publishing.md)与现有备份能力是基础。将版本、元数据、外部驱动、索引与调度恢复放在一次隔离演练中，核验租户边界和禁止重复发送。高可用、容灾等级、组织同步频率需结合实际客户部署确定。

## 4. 评测与放量的分界

- **回归**关注是否退步。保留题目、业务时钟、语义版本、模型与权限摘要，逐题对比错误执行、未回答、误推和待复核。多列、排序和明细分别校验。既有并列排名问题应在新题明确并列规则，不修改冻结标注。
- **泛化**关注未经调优的首次表现。按业务库、提问来源和语义题族整体留出，替换列名、词序、单位、权限及干扰表，避免只替换数字。增加大目录、真实模型与不同方言的独立对照。用过的样本转回归，不重复报首测。
- **正式准入**沿用 [P4 材料规则](business-blind-validation.md) 与 [AutomationEvidence](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/AutomationEvidence.java)。自动选表要求独立题集、自动选用后的零错查、准确率下界和影子一致性、观察期及管理员确认。正式题集数量与实际自动选用次数是两个分母。告警另看已知原因错误归因、真实误报回放、收件人评价和观察记录。
- **业务方暂时无法集中出题时**，继续做工程迭代与受控试用。可以分批收集获授权的任务意图，由未参与调优的业务人员独立复核参考查询与可接受的澄清。未满足独立性时保留“未完成正式验收”，不转填正式报告。财务签认、真实告警回放和 Oracle 环境验证分别跟踪。

建议每次评审用同一页展示“实现进度、工程回归、独立验证、开放范围”。某项功能可以已经交付，同时只对少量租户开放。
