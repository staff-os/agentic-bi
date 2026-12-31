# W7 详细设计 · 答案可信度、历史核对与业务对账

[研究与实施顺序](w7-w8-design.md) · [业务本体](w8-business-ontology.md)。第 1 节起保留原方案和建议目标，实际使用方式见下文。

## W7.1 实现范围

- Flyway V49 给 `dataset_quality` 增加规则版本、检查序号和绑定信息。`quality_run` 保存检查时间、业务日期、规则版本、绑定摘要、回刷标记和结果状态。超过 10 分钟未结束的运行由定时维护标为未完成，运行记录保留 90 天。历史结果不补造检查证据。
- 管理接口 `GET /api/v1/quality/datasets/{key}` 增加 `ruleRev` 与 `appliedSeq`。规则即使改回同一内容也获得新版本；同一版本内，晚返回的旧检查不能覆盖新结果。超时保留原通知去重记录，质量摘要按本次未完成处理。
- 查询响应增加可选 `quality`。按本期、比较期和实际限定日期的并集评估主表范围。缓存命中后重新评估，单数据集可返回日期数及最近检查日，跨表不累加日期数。不返回失败字段、样本值和业务行数。覆盖完整只说明已配置检查适用的主表范围，不能证明每一笔数据正确。
## W7.2–W7.5 使用说明

- **质量策略**。在数据集的数据更新页先保存检查项，再展开自动结论策略。默认 NOTICE 只提示。租户管理员可选择 HOLD_CRITICAL 或 REQUIRE_FULL。前者暂停出现严重失败且尚未有效复查的自动判断，后者还要求全范围通过。暂停时保留授权查询和数值提醒，告警不新增或恢复异常。策略使用乐观锁，读取与更新入口为 `/api/v1/quality/datasets/{key}/policy`。
- **历史依据**。问数回答和归因报告的「核对依据」可查看取数与返回时间、口径及原检查。只有能还原原日期、比较期和筛选的单条语义查询才提供重算。多步报告、缺少原查询的记录以及多对象路径需要重新发起。证据只关联原事件，随事件删除。撤权或无法确认仍授权时隐藏数据。
- **冻结报表核对**。在「数据集 → 财务对账」选择同单位、可按月求和的实际与控制指标。控制表必须单独上传、建模和发布，控制指标需要能按明细读取。只核对总计时每月一行；按组时每组一行并用 `__TOTAL__` 另列总计。两侧均须有完整权限，或限定同一单一组织。冻结批次和来源凭据使用脱敏编号。由另一名有权管理员或财务复核人确认。执行者可以取消任务和查看自己的记录。明细保留在执行节点内存 15 分钟，汇总保留 90 天。跨节点访问有可能仅显示汇总。
- **练习评测**。按本次验收约定使用 120 道自编练习题，使用 `scripts/p4/run.py run <仓库外目录> --smoke --vary dataset-choice --ports <关闭端口> <启用端口>`。需先冻结输入并在两端准备相同的数据和口径。在「自动化准入 → 本机查看练习对照」读取生成的 smoke-report.json。练习材料与结果留在仓库外。正式准入沿用原有独立题、真实告警回放与观察期要求。本次不改变租户开关。

## 1. 用户能得到什么

| 入口 | 首屏回答 | 展开后 |
| --- | --- | --- |
| 问数和自助分析 | “3 月回款 220 元。只检查了 3 月 20 日，整月质量尚未核实。” | 本期和对比期、指标版本、实际条件、时间范围、截断、检查日期、数据截至时间和查看依据 |
| 看板和订阅 | 单个组件提示“数据已更新，检查发现异常” | 只标受影响的组件。看板汇总按组件数去重，导出和订阅沿用同一风险说明 |
| 告警和经营报告 | “本次数据检查未通过，暂不判断是否恢复。” | 未发送自动结论的原因、核验时间和重试状态。未知不能算业务恢复 |
| 数据管理员 | 按数据集查看检查时间、覆盖日期、规则版本与上次异常 | 继续使用原质量管理入口，允许重新检查。普通读者没有此操作 |
| 财务核对人 | “总额一致，两个区域金额不一致。” | 在授权范围分列实际、控制数、差额和比较口径。范围不一致时先提示待复核 |

沿用 [DESIGN.md](../../DESIGN.md) 的研报区、口径溯源、原位展开和键盘交互。风险说明放在结论旁边，不能只靠颜色或悬浮提示。会话正文与底部输入区保持原布局。弹窗关闭后焦点回到触发按钮，更新通过非打断式状态区朗读。共享机器人仅发允许的提醒与链接。

**四个事实分别判断**。数据时效说明是否按期到达。质量说明已检查的规则是否通过。结果完整性说明是否取全。对账说明能否与某一份独立报表一致。四者不能相互代替，不给一个合成的“可信度百分比”。

## 2. 现有路径和改动位置

| 模块 | 已有机制 | 拟议改动 |
| --- | --- | --- |
| bi-domain | [QualityService](../../backend/bi-domain/src/main/java/io/staffos/quality/QualityService.java)按数据集检查非空、组合键、行数波动。最近完整日受小时结束时间影响 | 继续只在库内统计。增加检查运行编号、适用范围和规则版本，独立的 QualityAssessment 聚合判定 |
| bi-app | [JdbcQualityStore](../../backend/bi-app/src/main/java/io/staffos/app/store/JdbcQualityStore.java)按租户和数据集更新最近结果，用规则 JSON 防止旧检查覆盖修改 | 增加单调序号，防止规则 A→B→A 和旧任务晚返回。QualityConfig 注入批量查询实现 |
| bi-engine | [QueryService](../../backend/bi-engine/src/main/java/io/staffos/query/QueryService.java)的 current 在缓存命中和普通查询返回时更新时效。指定模型的 execute 和 allRows 直接调用 run | 在 query.result 定义只读 QualityLookup 端口，由上层注入。current 统一装饰在线结果。指定模型的试算、历史重算、对账显式用对应快照评估，不能误贴线上状态 |
| bi-agent | [Answers](../../backend/bi-agent/src/main/java/io/staffos/agent/Answers.java)组装问数结果 | 追加可选摘要，沿用现有事件序号。普通对话不查询。自动计划及报告汇集所有必需步骤的状态，送审前和交付前检查 |
| bi-domain | [AlertRunner](../../backend/bi-domain/src/main/java/io/staffos/monitor/AlertRunner.java)逐人计算、通知、跟踪与自动解释。[ReportScheduler](../../backend/bi-domain/src/main/java/io/staffos/scheduler/ReportScheduler.java)按计划和收件人推进 | 在每位接收人计算之后、异常状态变更之前判定，保留既有延迟与复核规则。计划生成、人工重跑、定时执行共用同一判断 |

沿用 [ArchitectureTest](../../backend/bi-app/src/test/java/io/staffos/app/ArchitectureTest.java) 模块边界。bi-engine 的端口只声明 Scope、数据集、日期、版本与摘要类型，不能反向引用 bi-domain。bi-review 仍只接收隔离证据，不查元数据库、数仓或权限服务。审核通过也不能覆盖质量暂停。

## 3. 质量判定算法

### 3.1 构造实际覆盖范围

1. 用编译结果的 datasets、实际分支、ResolvedTime、compare 和 only 得到每个数据集实际参与的日期。日期是闭区间，工作日用明确日期集合。区分本期、基期、历史窗口。不能由提问原文猜测时间。
2. 每个分支记录时间字段、业务时区、数据集绑定版本与来源变更标记。未使用主时间字段、看不到分支时间、跨日时区不一致、滚动计算多读的日期不明时，覆盖标 UNKNOWN。分段表记录此次选中的段。SQL 网关未验证结果不宣称质量通过。
3. 以当前租户和实际用到的数据集批量读取运行摘要。共享数据集也按租户取。核对规则版本、数据集绑定、实际检查表、业务日及最新已知更新。先按每个覆盖单元选最新有效运行，再聚合。相同一天的多次检查不能重复计数。
4. 有日期的检查只覆盖对应日期。无日期整表检查只适用于同一无日期来源，注明“整表规则”。仅覆盖主表时，不对关联维表作保证。时间跨度大时用区间交集与已检查日期数，不按天发 SQL。历史已清理的部分算缺证据。
5. 错误、回刷通知、检查中途版本变化或规则重配使旧证据不能继续证明当前状态。无可靠变化信号时只写“截至检查时”，绝不将缓存版本当成冻结批次。检查与查询不在同一源快照时不声称逐行一致。

### 3.2 判定表

| 条件（同一范围按顺序判定） | 状态 | 对外含义 |
| --- | --- | --- |
| 未配置、停用或无规则 | UNCHECKED | 未启用检查，不显示通过 |
| 缺检查、检查报错、读摘要失败、证据过期或范围不明 | UNKNOWN | 暂时无法核实，说明原因类别 |
| 有适用的当前 FAIL | FAIL | 适用范围内至少一项失败，保留严重程度 |
| 没有 FAIL，但存在 UNKNOWN、空样本或预期检查缺项 | UNKNOWN | 依据不足 |
| 全部适用项目均 PASS | PASS | 仅说明已检查的项目 |

`coverage` 单独返回 FULL、PARTIAL、NONE、UNKNOWN。完全无交集时显示“此次日期未检查”，不得套用其他日期的失败。多分支汇总时适用 FAIL 优先，然后 UNKNOWN、UNCHECKED、PASS；部分通过只写“已检查部分通过”。即使某分支未知，也要保留另一分支确定的失败。最新检查报错时 [QualityResult.failing](../../backend/bi-domain/src/main/java/io/staffos/quality/QualityResult.java) 可保留旧失败用于去重，严禁据此构造本次 FAIL 或 PASS。若此前严重失败未被一次有效复查解除，单独以 `unresolvedCritical` 保持暂停。

### 3.3 自动执行控制

按租户和数据集设置策略，单项规则可标记为 WARNING 或 CRITICAL。默认 WARNING。多数据集取各自判定中最严格的执行限制。新策略先记录观察结果，不改原有业务状态。

| 策略 | 严重失败或未解除 | 部分覆盖、未知或未检查 | 普通人员手动查询 |
| --- | --- | --- | --- |
| NOTICE（默认） | 显示风险 | 写明覆盖 | 正常返回并提示 |
| HOLD_CRITICAL | 暂停自动结论及异常状态变化 | 提示 | 正常返回并提示 |
| REQUIRE_FULL | 同左 | 同左 | 正常返回并提示 |

- “暂停”使自动归因、自动建议、异常新建和恢复均跳过。达到原告警阈值时仍给接收人发送带风险说明的原数值提醒，保留关闭后不重复提醒的约定。未达到阈值时不伪造一次告警，失败通知沿用原去重方式。无法计算时不填零。
- 在 AlertRunner 的 fired、recovered、why 之前同时决定是否跟踪和是否分析。延迟、脱敏限制、基期缺失、质量暂停取并集。手动试运行只展示判断。恢复必须等下一次合格且可判定的业务检查，质量复查通过本身不能关闭异常。
- 计划执行中发现暂停时，保留已完成的授权数值，省略自动结论。定时报告在原允许的等待时间内重试，到期只交付允许的事实和风险提示，审查失败仍按原审查策略。计划按创建者计算时保留原全文边界，按收件人生成时逐人独立。
- 为避免质量服务故障绕过严格策略，任务保存已启用策略的版本引用。取不到当前策略又无法确认仅提示时，暂停自动结论，记录故障。明确未参与试点的租户保持原行为。自动化准入的管理员确认不能跳过本次检查。

## 4. 数据和并发设计

新增表统一带 tenant，时间戳用 UTC，日期按记录的业务时区。内外键都包含租户。迁移按落地时最新 Flyway 版本递增，兼容 H2 与 PostgreSQL。

| 对象 | 主键与主要字段 | 写入与生命周期 |
| --- | --- | --- |
| dataset_quality 扩列 | (tenant,dataset)，增加 rule_rev、next_seq、applied_seq | 保存规则递增 rule_rev 并清空最近结果，旧记录默认版本 0，重检前不补造历史 |
| quality_policy | (tenant,dataset)，rev、mode、severity_by_rule、updated_by、updated_at | 数据管理员编辑，严格模式由租户管理员确认。按版本条件更新，审计只记类型和版本 |
| quality_run | (tenant,dataset,seq)，rule_rev、binding_rev、scope_kind、day、started_at、checked_at、source_epoch、outcome、reason、critical、applied | 索引 (tenant,dataset,rule_rev,day,seq)。只存状态、覆盖和规则代号，禁止保存原值和数据库错误。建议保留 90 天 |
| answer_evidence | (tenant,id)，owner、parent_kind、parent_id、event_seq、executed_at、served_at、model_rev、acl_ref、source_ref、caliber_refs、dates、check_refs、quality_summary、completeness | 唯一 (tenant,parent_kind,parent_id,event_seq,owner)。只保存授权父记录引用及最小摘要。随父记录删除或更早按保留期清理 |
| reconciliation_spec | (tenant,id,rev)，owner、metric_ref、group_keys、unit、scale、rounding、period、scope_ref、source_ref、status | 每次改动新版本，冻结后不可修改。控制数访问需独立授权 |
| reconciliation_run | (tenant,id)，spec_id、spec_rev、batch_ref、requested_by、request_key、state、lease_until、attempt、版本指纹、各类计数、reason、started_at、ended_at | 唯一 (tenant,requested_by,request_key)。状态和汇总建议保留 90 天，不持久化业务行或原始分组值 |

**并发顺序。** 短事务分配 seq 并记录开始时规则与绑定，事务外执行库内计数。结束时校验绑定与更新标记，再以 rule_rev 相同且 applied_seq 更小为条件提交最近结果与运行记录。晚到或已失效结果只写 applied=false，不发通知。失败去重与上一条已提交结果比较，提交后投递。重复提交同一 seq 不能二次发送。检查过程崩溃由租约超时标为未完成，不覆盖新结果。

**缓存。** [QueryResult](../../backend/bi-engine/src/main/java/io/staffos/query/result/QueryResult.java) 增加可空 quality。先缓存未装饰的基础结果，命中后先用 ResultStore.share 取得当前用户 ID，再按本次 scope 装饰。质量改变不要求重新查数仓。缓存的原执行时间与本次读取时间分别记录，不能用刚通过的检查给旧批次补证。对账与指定模型试算绕过结果缓存。

## 5. 历史依据和重新核对

读取顺序为父会话或报告的当前可见性、当前租户模型、当前资产及行列权限、证据投影。不能仅凭 resultId 或历史权限指纹取回明细。会话只允许所有者，报告沿用原接收人授权，管理员没有额外读取个人问数的权利。无法证明旧权限仍覆盖时只展示“权限或范围已变化”，隐藏旧数值、条件与差异。此规则同时适用于历史回放、下载和新证据接口。

- 保存时从原查询记录引用条件，避免在证据、审计、学习或外部图中再存 SQL、问句、筛选字面量、行策略、参数或业务行。展示实际条件只从仍可访问的原对象生成。无 SQL 查看权限时由服务端移除物理绑定。旧会话缺条件时明确“无法复算”。
- “按原日期重算”固定本期、对比期、日历和显式日期集合。确认仍可表达后使用当前权限和当前已发布口径编译。若原条件无法完整还原、口径已删除或假期集合无法重建，拒绝执行。“按今天重新问”是独立操作。
- 分别列出 ACCESS_CHANGED、CALIBER_CHANGED、DATA_SIGNAL_CHANGED、CHECK_CHANGED、INCOMPLETE、UNEXPLAINED，可多选。只凭模型总版本变化不能判定口径变化。数据变化标记不是变化量证明；没有历史快照时只给两次观察，不推断唯一原因。
- 历史证据写入失败时普通查询提示“未保存核对依据”，不能显示已核验。严格自动任务暂停，人工对账不能落为一致。旧数据缺字段仍能打开。

## 6. 独立财务对账

### 6.1 首期边界

只支持一个已发布的可加金额指标、一个固定月份、单币种、零或一个稳定分组键。首期控制来源选择**单独授权的只读控制数据集**，由财务从独立报表导入并冻结，使用已有文件更新版本和访问控制。不得由被测问数导出再导入。记录批次、来源说明、冻结时间、财务复核人和范围；源库无法固定版本时要求提供冻结副本。控制数据集与被测数据集均须可见，控制数字不得传给模型。

两侧均使用同一当前 Scope 分别查询。控制范围需由财务登记为同一组织、同一授权粒度与同一时间口径。不能依据显示名或权限指纹相等推断数据范围相等。用户仅有华东明细权限而控制表只有全国总额时直接拒绝对账。先支持可明确校验的完整组织分区，任意行级条件无法证明等价时返回 SCOPE_UNPROVEN。控制表不能绕过文件导入、敏感列和导出权限。

### 6.2 执行顺序

1. 人工指定报表版本、批次和核对分区；禁止客户端传 tenant、任意 SQL 或伪造执行身份。验证 control_key 在批次和分区内非空且唯一，控制总计单独标识，不能误当作分组。校验须按原始行进行，聚合后的唯一性不算。无法按权限校验则退出。
2. 冻结两侧的语义版本、数据批次、币种、单位和时区。各自用 `QueryService.allRows`，不设置 limit，不带 Top N、预览、抽样、窗口筛选或结果缓存。分组与总计分别取，禁用默认补零。结束前重验版本、范围和授权。任一截断、超时、版本移动或来源不可比，整次待复核。
3. [QueryService.run](../../backend/bi-engine/src/main/java/io/staffos/query/QueryService.java) 会套用脱敏和标签。首期只比较可读且未经标签替换的标准编码维度，按原类型匹配。无原键、需脱敏、重复、空键、大小写或编码规范不一致均拒绝自动配对，不能按显示名合并。对照表分组与明确总计均不能为空。
4. 取两边键的并集。单边存在分别记缺实际、缺控制数，显式空值记待复核，0 是有效数。每组先按口径聚合，再用 BigDecimal 按财务批准的小数位和舍入模式比较，默认示例为人民币分、HALF_UP，差额为实际减控制。首版不支持相对容差或自动换汇。
5. 比较独立总计，再检查可加分组汇总与总计。分组舍入导致的差额单列复核，不自动抹平。一方有确定差异且同时有未知项时列出两类计数并标记不完整。只有全部范围完整且无差异时才为 MATCHED。对账相符不改变数据质量状态。

### 6.3 状态、幂等与接口

任务从 QUEUED 到 RUNNING，再到 MATCHED、MISMATCH、REVIEW_REQUIRED、FAILED 或 CANCELLED。读取超时和不可比为 REVIEW_REQUIRED，基础设施异常为 FAILED。只在排队或运行中允许取消。用租约和 attempt 条件写终态，旧执行者不得覆盖重试。重复请求相同键和参数返回原任务，参数不同返回 409。明细仅在授权执行者的短期结果中可读，过期需重新执行并产生新记录。终态不允许手工改成 MATCHED。

以下路径均以 `/api/v1` 开头，属于草案。现有 `/quality/datasets/{key}/check` 继续负责人工重检。

| 方法与路径 | 请求与返回 | 权限 |
| --- | --- | --- |
| GET /quality/datasets/{key}/policy | 返回 rev、mode、规则严重度 | 本租户有权管理该数据集者 |
| PUT /quality/datasets/{key}/policy | expectedRev、mode、severityByRule，返回新 rev | 版本冲突 409，严格策略须管理员 |
| GET /evidence/{id} | 返回原日期、授权轨迹、原检查与当前检查、允许操作 | 按父记录和当前权限投影，不可见统一 404 |
| POST /evidence/{id}/recheck | mode=ORIGINAL_DATES，返回新执行引用与差异码 | 按当前请求人重新编译，不覆盖原答案 |
| POST /reconciliations | metric、controlDataset、batch、groupKey、period、unit、scale、scopeRef | 已获两侧核对权限者创建草稿 |
| POST /reconciliations/{id}/freeze | expectedRev、sourceAttestation，返回冻结版本 | 财务复核人，须与提交者分离 |
| POST /reconciliations/{id}/runs | rev，Idempotency-Key 请求头，202 返回 runId | 核对人，后台执行前再次鉴权 |
| GET /reconciliation-runs/{id} | state、完整性、各类计数、可选短期明细引用 | 执行者仍具备两侧权限才返回 |
| POST /reconciliation-runs/{id}/cancel | expectedAttempt，返回最终状态 | 仅执行者，已终态返回 409 |

问数响应增量示例。旧客户端忽略新增字段，旧消息没有此字段时显示“无历史检查记录”。

```json
{
  "quality": {
    "outcome": "PASS",
    "coverage": "PARTIAL",
    "checkedDays": 1,
    "requestedDays": 31,
    "lastCheckedDay": "2026-03-20",
    "decision": "NOTICE",
    "reasons": ["PARTIAL_PERIOD"]
  }
}
```

范围统计只针对示例的单数据集自然日。跨表按依赖分别算，不能把多个数据集同一天的检查累加。普通读者只能看到已授权的数据集级结论，无权查看规则列或有行级限制时只显示通用风险与执行限制，不展示全表数量、其他组织或敏感字段名。

## 7. 企业验收、运维和回归

- 依据[真实业务盲测](business-blind-validation.md)独立冻结至少 300 道首问，随题记录无业务含义编号。题目、答案和成绩原件在仓库外，准入只收首次汇总。报告分列正确、错误执行、澄清、待复核、自动选用覆盖率和区间。少量演练、公开题或 428 道开发回归不能替代。
- 复用 [AutomationEvidence](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/AutomationEvidence.java) 的 14 天观察、单侧 95% 下界至少 95%、自动选用错误执行为 0、已知样例错误归因为 0、误报率至多 5%、审查未通过至多 20%。按各能力分别报告。现行管理员可明确知情后例外启用，建议在试点记录偏离原因，保留自动退回。
- 先仅记录，再对单租户展示，最后按数据集启用暂停策略。撤回展示功能时已启用严格策略仍由服务端执行。旧版本无法执行严格策略时，先暂停对应任务再降级。新增列和历史表保留，避免回滚丢失证据。
- 建议验收预算为单次查询最多一次批量读取检查摘要，不新增源库扫描，10 个数据集、90 日记录、同环境预热后 1,000 次请求对比增加的 P95 耗时目标不超过 50 ms。对账使用单独队列，首期每租户并发 1，重试需重新鉴权。记录查询装饰耗时、状态、跳过原因、任务超时与冲突，禁止将用户名、问句、字段值和数据集名作为指标标签。

| 测试组 | 新增场景 | 必须联跑的既有代表用例 |
| --- | --- | --- |
| QualityAssessment、QualityRun | 晚返回、A→B→A、上一轮失败本轮超时、小时未完、跨期、分段、共享数据集不同租户 | QualityServiceTest、QualityApiTest、FreshnessServiceTest、quality.test.ts、@freshness |
| EvidenceAccess | 缓存命中后才失败、用户换组、记录过期、删除、报告重放、旧事件缺字段、无 SQL 权限 | SharedResultsTest、SharedResultsApiTest、ExportAccessApiTest、QueryApiTest、SessionStreamTest、@dialogue、@dashboard-rows |
| QualityDecision | 一人失败一人正常、不可判定不恢复、手动和定时一致、自动分析失败仍送原告警 | AlertAnalysisTest、AlertIncidentTest、AlertReplayTest、MonitorReadinessTest、OperationsTest、ReportRecipientApiTest、@alert-analysis、@report-recipient、@operations |
| Reconciliation | 等额对调、空与零、大数差一分、重复和脱敏键、正好上限与上限加一、并发撤权、任务抢占 | MetricApiTest、TenantIsolationTest、ApiContractTest、ArchitectureTest、@metric-access，新增 @reconciliation 与 @answer-quality |

落地时同时执行 [AGENTS.md](../../AGENTS.md) 和[建模回归规则](../regression/modeling.md)对应的完整门禁，更新 OpenAPI、前端类型、设计系统和操作说明。表中包含后续阶段验证计划。另见[独立 SQL 样例](w7-w8-design.md#3-共同验收数据)。
