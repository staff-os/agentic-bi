# 问数 P0 实施与复验

本文对应[整体设计第 10 节](nlq-architecture-and-generalization.md)。本次仍从一张已同步主表出发，允许自动建议维表。整库多事实拆分、批量创建多份草稿属于 P1。所有试验在隔离环境中进行，未启用生产自动选表或写入正式准入。

## P0-A　让结果可以独立复核

- 固定工程题仍以 `rules.tsv` 和原评分为准。[EvaluationDiagnosis](../../backend/bi-app/src/test/java/io/staffos/app/eval/EvaluationDiagnosis.java) 使用结果血缘里的实际数据集，有实际血缘时不能按提到的指标猜来源。原判正确但绑定异常的题进入诊断，保留原判。历史合成事件没有血缘才沿用原来的推导。
- 用 `-Dbi.eval.nlu=true` 复核原句。离线 [RuleEvidence](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RuleEvidence.java) 新增显式相除、单成员排除、时间分组与比较，保留原文位置。多义、未消费片段和隐含分母无法形成独立计划。先读原文，再由 [PlanVerifier](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/PlanVerifier.java) 核对最终查询。它不授权取数。
- `nlu-bindings.tsv` 并排记录实际数据集和口径摘要、限定来源是否命中、日期解算、粒度及排序。工程基线 255 个回答中可独立比较 43 个，扩展后 63 个。原有的一处来源差异经血缘确认是限定来源与隐式来源一致。另一处时间范围相同，但粒度和排序不同，仍保留差异。不能把「日期相等」升级为「整条计划等价」。
- 陌生业务历史评测新增 `*-bindings.tsv`。每轮从本轮事件序号起点取结果，检查序号连续、重复回答，按用户读取完整暂存行。[BindingAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/BindingAudit.java) 另按列序和行多重集合核对，严格区分缺列、空集、空值、零和扩行。额外列、舍入或顺序差异标为复核。只有首行、名称或明细数参考时单列部分验证，缺逐轮参考时记为未覆盖。选择数据集报告增加未介入、未核完和来源不符数量。
- 新域材料另行冻结所有轮次，用独立参考库计算，不能借用上述历史评测的宽松比较。返回数字但不符、无权取数、需澄清却执行，都是停止放量的理由。

## P0-B　把建模依据传到业务对象

[AutoModeler](../../backend/bi-domain/src/main/java/io/staffos/modeling/AutoModeler.java) 采用粒度后，将可复核的身份依据写入可选字段 `DatasetSpec.base.grainEvidence`。其中 `fields` 为按源键顺序排列的逻辑字段，`kind` 为表角色，`batchOnly` 表示是否仅本批文件有效，`sourceVersion` 和 `fingerprint` 用于变化检测。旧草稿可缺少该字段，客户端不能靠自行计算摘要取得可信身份。

1. JDBC 按真实主键整组绑定，缺列、重复映射、度量冒充标识、敏感键、分段底表和不完整目录均不授予自动身份证据。隐藏列不因选择粒度自动公开。
2. 发布时重新查验真实主键或文件本批次非空唯一性。过期依据撤销并提示重新核实，不取代手工发布仍需满足的校验。单批唯一不能推断永久身份。
3. [GrainReview](../../backend/bi-domain/src/main/java/io/staffos/modeling/GrainReview.java) 从已发布修订与当前已同步目录读取依据，不扫描业务行。[OntologyAdvice](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/OntologyAdvice.java) 再按当前权限核对完整字段。少一列就停止自动对象建议。代码管理目录保留原人工确认入口，管理员可对旧手工数据集重新分析或手工创建对象。采用、审批与发布仍分开。
4. [MeasureBasis](../../backend/bi-domain/src/main/java/io/staffos/modeling/MeasureBasis.java) 汇总同数据集可见的已发布计量证据，区分求和、计数、独立对象和单位冲突。已发布单位只能帮助判断量纲，不能自动批准过滤、币种或业务定义。

### 期末实物存量

[StockSnapshot](../../backend/bi-domain/src/main/java/io/staffos/modeling/StockSnapshot.java) 对新增的存量表达要求明确数量单位、快照语义和可用的日期粒度。JDBC 复核主键中是否包含对象和日期，保留原有常规库表存量词形的兼容路径。文件只允许一列明确的对象编号与一列日期，通过库内聚合检查组合非空、唯一。期初、平均、变化量、入出库流量、价格、占比和阈值不可当成期末实物数量。

建议采用半可加的求和口径，沿用引擎按周期内有数据的最后一天汇总的规则。若不同对象上报时间不齐，不能推断缺报对象的最新余额，也不能宣称已经核实快照完整性。另需通过时效和业务对账核实。

### 画像、模型示例与升级

运行 Flyway V68，给 `field_value_profile` 增加可空的 `binding_hash`。旧记录无采集依据，须在相应数据集重新采集才会被使用。刷新按表事务替换。源版本、同步批次、数据集或字段绑定变化会使旧记录失效。同一物理表由不同数据集重新采集时，旧数据集可能需要再次刷新。目录与问数不会自动重采样。

[ProfileBinding](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/ProfileBinding.java) 将画像限制到采集时的主表字段。临时模型因限定来源或补充成员而改变版本时，仍需逐项核对当前已发布的数据集、指标与维度。多来源共享维度无法唯一定位、行权限受限、敏感或脱敏字段、计算列及关系表字段都不能借用主表兜底值。画像是解释线索，不等于授权的业务成员。

[上下文包](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SemanticQueryContextPacker.java) 补充数据集与可加性。部署配置 `BI_LLM_EXAMPLE_TENANTS` 为允许模型接收已验证示例的租户键列表，以英文逗号分隔，默认为空。示例需经租户、可见指标、维度和当前范围重新试编译，带过滤、汇总条件或临时投影的样例不进入提示。须确认示例问句本身也获准外发，再配置对应租户。精确命中的本地已验证查询仍走原有流程。

## P0-C　原句核对与陌生目录问数

[QuestionCheck](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionCheck.java) 使用原句、已授权语义目录和可复用的成功计划，检查明确配对、否定、成员、除法两端、空值要求和连续修改。普通问数、投影追问、分析计划与按问题创建看板在相应入口复核。手工提交的 SemQ 不伪造原句证据。

| 配置 | 实际行为 |
| --- | --- |
| `BI_QUERY_CHECK=OFF` | 关闭新增检查，不移除已有权限、条件保留和编译检查 |
| `SHADOW`，默认 | 记录可核对项与差异，不修改原答复，不增加业务查询 |
| `ACTIVE` | 明确发现遗漏、冲突或检查不可用时停止并提示修订。未覆盖项仍走原有校验 |

该开关按服务实例生效，调整配置后重启。计数器 `bi.question.check` 只有模式与固定结果码。关闭核对器不会关闭解析和建模增强。回退解析或建模需回到对应程序版本，回退前确认旧版兼容新草稿并保留备份。含新证据的草稿不能假设旧客户端能无损重写。退回观察不改变既有自动化准入。

- 新的组合问法按原句分别绑定来源、行筛选、指标、分组、汇总后条件与排序。明确成员通过 `QueryService.values` 按真实授权核验。两组配对不能拆成两个互相独立的多选。遇到候选并列、缺成员、否定范围不明或条件未完全识别，停止该解释。
- 同范围比率逐一核查可加性、单位和业务时间，已发布等价指标优先。单笔比较先落在原始列，汇总门槛保留在 `having`，明确判空和比较零值不互换。字段无权、重名、缺少单位证据时不允许舍掉原条件。
- 支持明确年月、自然周期、滚动时间与修改日期同时取消前 N。改问保留未修改的过滤结构、分组、排序、计算、时间角色和比较含义。仅在原始计划能还原时继续，不从失败记录恢复。
- [筛选冲突检查](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/FilterConflict.java) 核对同字段的等值、包含、排除和判空。多个包含集合取交集，再减去排除集合。不同「或」分支分开判断，只有每个分支都无法成立时才判这一组冲突。普通问数在原有完整性检查中也执行这项保护，关闭附加观察不会放行明显冲突。该检查不推断任意区间或跨列约束是否可满足。
- 双字段配对按授权词表核实整段、所有可行切分和所属列。连接词也可能是名称的一部分。完整值、多种切分或多个字段都能解释时先询问。对照「先筛记录再合计」和「合计后筛分组」，前者要求原值证据，后者要求分组和汇总条件。
- 计量条件先分清数量级和物理单位。「千克、千米、千瓦、千瓦时」保留完整单位，按可验证的量纲处理，不能再把单位首字当成数字倍率。成员限定与另一原列判零同时出现时，两项必须同时绑定，原列不自动成为第二个输出指标。
- 环比时间变更时，核对器按原指标、变化类型、比较符、数值和方向匹配前后两条实际比较列，并独立核查新日期及对照期。由周环比切换到月环比，合法的列后缀会变化；改变阈值、漏掉条件或换成别的指标仍视为冲突。

### 可重复的工程反例

用[设计中的订单例子](nlq-architecture-and-generalization.md)构造隔离 H2 库，增加两组织使用相同门店号、商品行与退款多对多、跨月退款和库存快照。经空白目录自动建模、保存和发布后，以 SemQ 执行分组和权限对照。全域支付额 180，东区角色只得到 150。当月退款 15，截至次月的退款 35。这组数据中两种净额分别为 165 和 145，采用独立相减核对，并未把两种净额自动注册为指标。故意少连组织键得到 360，错误平铺商品与退款得到 30。库存最后一天 4 + 9 = 13，未累加前一天的 100。该工程例子只验证指定计算路径，不计入陌生业务首测。

## 复验方式

在没有外部模型、数据库或真实投递配置的隔离测试环境执行。后端按标准生命周期或仓库并行验证运行，另以 `-Dbi.eval.nlu=true` 核对独立证据。浏览器用打包后的同一版本和本地替身。

```powershell
node backend/verify.mjs
python -B -m unittest discover -s scripts/p4
python -B -m unittest discover -s scripts/p4/tableqa
Set-Location frontend
npm run check
npm run build
Set-Location ../e2e
$env:BI_QUERY_CHECK = 'ACTIVE'
npm run e2e -- --tags "@auto-model or @auto-publish or @business-object or @dataset-choice or @clarification-edit or @query-reuse or @field-lineage or @metric-access or @question-ratio or @question-conflict or @sql-rules or @query-diff"
```

同题比较必须固定角色、业务时钟、数据、目录和选表模式。对照关闭与影子时要求可见回复一致。基线与候选都用独立管理员定义对照和仅采用核实建议的辅助组，原表建议另存。新域输入、参考结果、构建清单和首次成绩在仓库外分批保存。脚本模拟人工模型不代表有人实际计时，隔离合成验证不能登记为客户准入。
