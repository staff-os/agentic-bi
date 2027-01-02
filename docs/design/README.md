# 智析 BI（agentic-bi）设计文档索引

本目录收录**智析 BI**从总体架构、核心引擎原理到各业务专题、评测体系与运维部署的完整设计文档。修改代码前的回归要求按领域收录在 [`docs/regression/`](../regression/)，入口为根目录 [AGENTS.md](../../AGENTS.md)。建议新加入的开发者与 AI Agent 按「总体架构 → 核心引擎 → 专题设计 → 评测与运维」的顺序阅读。

## 一、总体架构与核心实现原理

| 文档 | 覆盖范围 |
| --- | --- |
| [总体架构设计](architecture.md) | 六大后端模块分层、ArchUnit 硬性边界、端到端请求与数据流、多租户安全隔离、存储与多实例拓扑、React 19 双栏研报前端架构 |
| [智析 BI 如何把业务问题算对](nlq-accuracy.md) | 自动建模与本体建议、两种问数入口、编译执行、默认开关、题集统计和后续准确性验证建议 |
| [问数准确性三项 P0](nlq-accuracy-p0.md) | 独立数字验证、原句条件核对、对话对象计划与自动关联复验 |
| [问数技术设计与演进方案](nlq-architecture-and-generalization.md) | 从自动构建数据集到答案核对的完整流程、成熟产品对照、工程实测、陌生业务泛化和分阶段验收 |
| [问数 P0 实施与复验](nlq-p0-delivery.md) | 实际绑定与逐轮结果复核、复合身份与量纲证据、画像范围、条件保留、核对开关和隔离验证 |
| [整库建模 P1](database-modeling-p1.md) | 整库目录分析、事实与快照拆分、维表验键、多份草稿审核、取消与中断恢复、业务对账和独立验证 |
| [问数 P2](nlq-p2-delivery.md) | 多语言目录召回、跨数据集独立汇总、历史复合键和观察时点、预览确认、租户回退与独立验证 |
| [问数 P3](nlq-p3-delivery.md) | 自动生成词义、同源实体识别、行级与汇总筛选、自然语言跨事实对齐及自动建模独立盲测 |
| [问数语言包](language-packs.md) | 多语言资源、命名词组、词法边界、接入示例和防回退检查 |
| [问数与自动建模规则审查](nlq-audit.md) | 字段和表角色、语义召回、成员排除、单位换算与执行前核对 |
| [模型辅助语义推断与实体消歧](semantic-inference.md) | 模型开关、字段元数据边界、结构化反查、跨事实角色证据、确认和回放 |
| [语义查询引擎实现原理](semantic-query-engine.md) | `semq/v1` 查询协议、语义绑定与 `CaliberTimeline` 口径切换提示与分段底表、Calcite 确定性编译、多方言适配、`SqlGateway`、行列权限下推、时间与节假日解析、结果缓存与暂存 |
| [快慢双路径 Agent 与独立审查](agent-and-review.md) | 意图分流（`IntentRouter`）、对话与混合解析（规则 + LLM + `SemanticQueryContextPacker`）、自动选数据集、DAG 归因规划与并发执行、分析工具箱与独立隔离审查（`bi-review`） |
| [UI 设计系统与工程防线](ui-design-system.md) | 石墨极简（Monochrome Graphite）设计语言、HeroUI v3 + Tailwind v4 防碰撞规范、无障碍与 E2E 语义钩子（配合根目录 [DESIGN.md](../../DESIGN.md)） |

## 二、对话式问数与智能分析

| 文档 | 覆盖范围 |
| --- | --- |
| [对话式问数工作台](conversation-workspace.md) | 双栏研报工作台、连续归因交互、逐层定位、报告下载与常用问题 |
| [问数对话分流](dialogue-routing.md) | 寒暄/帮助/元数据咨询与取数意图分流、目录卡片、会话事件序号合并 |
| [多语言意图识别、业务槽位抽取与统一语义 IR](multilingual-nlu-ir.md) | [阶段 0、1 规则对照](multilingual-nlu-baseline.md)与[阶段 2 意图分类](multilingual-intent.md)，覆盖原句证据、本地模型、影子比较及禁止取数检查 |
| [阶段 2.1 多语言意图独立对照](multilingual-intent-21.md) | 原 Java 分类器、multilingual-e5-small 和 XLM-RoBERTa 的冻结、微调与对照训练，按语言核对 F1、拒判与回退 |
| [阶段 2.2 E5 混合语言与意图歧义](multilingual-intent-22.md) | 两轮 GPU 训练、两套独立盲题和同题复验，单列高分误判、建议覆盖率及业务动作风险 |
| [魔搭模型与跨行业问数](multilingual-modelscope.md) | E5-base 微调、Qwen3-Embedding 分类和 Gretel 训练样本对照，分开记录新盲题与历史复测 |
| [E5-base 中文保持与跨行业验证](e5-base-transfer.md) | 六个保留行业首测、四批历史题复验、置信度校准及错误动作接纳 |
| [E5-base 知识蒸馏与回退复核](e5-base-distillation.md) | 单模型蒸馏、两轮跨行业盲测、五批历史逐题对照、建议覆盖率与单条计时 |
| [多轮问数](multi-turn-qa.md) | 追问上下文（`QuestionFrame`）、澄清选项、理解修正、两指标比例、按变化排序、收藏与反馈 |
| [单表问数与实体消歧](single-table-qa.md) | 单表明细查询、列注释与计量词理解、实体名称查找与消歧、限定数据集评测 |
| [陌生业务库问数](unfamiliar-business.md) | 零样本接入陌生库、自动选数据集（`DatasetPicker` / 影子模式）、关联推荐与冻结留出集 |
| [图谱辅助问数](graph-assist.md) | 指标目录图谱候选裁剪（`BI_GRAPH_ASSIST`）与影子评测 |
| [图谱辅助归因](graph-attribution.md) | 同期业务事件召回、比率/复合指标构成拆解（`BI_GRAPH_ATTRIBUTION`） |
| [大模型管理与切换](model-management.md) | 租户级对话模型与向量模型热配置、降级链路、按会话切换与本地规则引擎回退 |

## 三、自助分析、交互式看板与智能增强

| 文档 | 覆盖范围 |
| --- | --- |
| [自助分析](self-service-analysis.md) | 拖选指标与维度作图、分析计算（占比/累计/移动平均/排名）、时序预测与复用 |
| [交互式看板](dashboards.md) | 自由画布布局、页签轮播、全局筛选与联动、交叉表与权限重算、自由下钻、跨看板跳转、版本历史与整板导出 |
| [智能检索、时序预测与 MCP](intelligence.md) | pgvector 语义检索、内置 Java 时序预测/MAD 异常检测/置换检验、MCP Streamable HTTP 协议 |

## 四、数据源、建模、指标治理与数据血缘

| 文档 | 覆盖范围 |
| --- | --- |
| [直连数据源（SQL Server / ClickHouse / Oracle）](direct-sources.md) | 企业直连数据源能力边界、Oracle 部署方驱动安装与只读安全约束 |
| [SQL 方言与 JDBC 适配](dialect-refactoring.md) | `DialectId`、`QueryDialect` 分库方言继承体系、`CalcRenderer`、`SqlText`、`GatewayDialects` 与 `JdbcAdapter` 协议策略 |
| [数据集与语义建模](dataset-modeling.md) | 物理表同步、关系建模、维度与时间字段、草稿/发布校验与代码管理模型 |
| [计算字段、分组字段与 SQL 数据集](calculated-fields.md) | 计算表达式编译（`CalcSql`）、分箱分组字段、自定义 SQL 视图只读审查 |
| [自动建模与建模成本验证](auto-modeling.md) | `AutoModeler` 字段/关系/指标草稿建议与主外键实时校验 |
| [指标管理与口径治理](metric-management.md) | 指标目录、口径版本与试算、分级会签、定时生效、复合指标与 ECharts 交互式指标关系拓扑图 |
| [字段血缘图](field-lineage.md) | 查询编译期字段/规则/指标/派生列依赖追踪（`LineageBuilder`）、服务端权限剥离与三层口径溯源视图 |
| [血缘和影响分析](impact.md) | 数据集/字段/指标影响预览、发布模拟与试编译、企业数据血缘中心、可选 Neo4j 远端图谱同步 |

## 五、可演进语义本体与评测体系

| 文档 | 覆盖范围 |
| --- | --- |
| [本体增强](ontology-enrichment.md) | 按需多路召回上下文包、五层评测归因、生产 SQL 规则抽取与三道关校验、脱敏值域画像、`SemanticQuery` 编辑 Diff 飞轮、口径切换提示与分段底表 |
| [业务概念治理与在线召回](hint-governance.md) | 业务词义提案、双人审批、回放试编译、租户在线模式切换与回退 |
| [业务词义评测](ontology-evaluation.md) | 规则/字面/本体/组合四组对照评测与冻结题集维护规范 |
| [向量与本体联合验证](vector-hints.md) | 业务口语 Embedding 向量召回与本体校验联合评测 |
| [持续进化与效果验证](continuous-learning.md) | 脱敏短语信号采集、知识缺口、口径沉淀卡片（`SettlementCard`）与已验证问句闭环 |
| [统一问数评测集（428 题）](question-evaluation.md) | 428 题统一回归集结构、正确率与零错误执行率门禁、运行与复核方式 |
| [企业真实业务盲测](business-blind-validation.md) | 真实业务盲测组织流程、独立标注与验收报告规范 |
| [可信度提升与自动化准入方案](trust-and-automation.md) | 审查扩维、盲测评分修正、自动选数据集与告警自动归因的按租户准入（已实现，正式盲测等待题目） |

## 六、企业安全、运营闭环与部署

| 文档 | 覆盖范围 |
| --- | --- |
| [租户归属](tenant-ownership.md) | 语义对象租户归属表、引擎层强过滤、共享目录编辑权与升级兼容性 |
| [账号与登录](accounts-and-sign-in.md) | 本地账号管理、临时密码、登录锁定、OIDC 单点登录与 StaffOS 网关鉴权 |
| [数据权限管理](data-permissions.md) | 角色、业务域、数据集行列级权限（含排除与限制性规则）、密级脱敏、临时授权与导出管控 |
| [数据新鲜度与数据质量](data-freshness.md) | 更新时效（日/小时/分区）、延迟影响追踪、数据质量检查（空值/主键重复/行数突变）与定时同步 |
| [订阅与告警](subscriptions-alerts.md) | 多条件/异常波动告警、告警自动归因与审查门禁、异常恢复跟踪与站内信/多渠道投递 |
| [文件建模、经营周报与多实例](report-operations.md) | Excel/CSV 文件源导入、按收件人权限生成的日/周/月报、多实例快照同步与分布式锁 |
| [第四阶段企业集成与移动端](phase-four.md) | 企业推送渠道（企微/钉钉/飞书）、外部接口分页与增量快照合并、移动端适配 |
| [GHCR 镜像发布与部署](container-publishing.md) | Docker 多阶段构建、独立体验与平台部署镜像差异、Compose 部署与升级说明 |
| [W7 与 W8 研究及实施顺序](w7-w8-design.md) | 现状核查、外部研究、设计取舍、可执行样例、里程碑 |
| [W7 答案可信度与业务对账](w7-answer-trust.md) | 质量策略、历史核对、财务对账及练习评测 |
| [W8 业务本体](w8-business-ontology.md) | 业务定义、元数据建议、受权查询、历史归属与发布评价 |
| [产品路线图](product-roadmap.md) | W7–W11 优先级、下一阶段迭代、目标差距算例与放量条件 |
| [四项 P0 联合设计与并行计划](p0-delivery-design.md) | 研究依据、契约、并行依赖、五个交付检查点与回退 |
| [W7.6 跨入口口径](w76-query-reuse.md) · [W7.7 评测与放量](w77-evaluation-gates.md) | 转换判定、权限、重算、独立留出及业务操作测试 |
| [W9.1 目标版本](w91-goal-versions.md) · [W9.2 经营进度](w92-goal-progress.md) | 月度目标、组织授权、计划修订、进度曲线和差距核验 |
| [W7.6 口径保护](w76-implementation.md) · [W7.7 离线评测](w77-implementation.md) | 来源预检、评测 CLI 与[真实浏览器采集](w77-stage-two.md) |
| [W9.1 版本管理](w91-implementation.md) · [W9.2 进度查询](w92-implementation.md) | 经营目标管理、分版比较、问数、看板与水位凭据 |
| [主线能力盘点](roadmap-audit.md) | W0–W8 交付边界、跨入口口径复现、后续缺口与代码依据 |
| [Agent 工程实践对照与改进建议](agent-engineering-practices.md) | 对照 @poteto 的 Agent 工程做法，核对验证、硬约束、审查与交付的落地情况，跟踪改进进度，给出后续建议 |
| [《How to be like @poteto》中文导读](agent-engineering-reading.md) | 上述文章及其引用材料的主要观点、阅读顺序和出处 |
| [每周交付指标](delivery-metrics.md) | 返工率、首次审查通过率等指标的定义和逐周记录，由巡检脚本更新 |
| [后续开发计划](development-plan.md) | W0–W6 迭代复核、完成状态与边界取舍记录 |
