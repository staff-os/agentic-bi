# 问数准确性三项 P0 的设计、实施与验收

本文对应[准确性分析第 8 节](nlq-accuracy.md)提出的三项优先工作。早期的[问数 P0](nlq-p0-delivery.md)已经实现行身份传递、实际绑定核对和部分原句检查。这里沿用这些能力，补足数字、单项条件和关联完整性验证。

## 1. 先核对主线变化

技术基线为 `d27f23e3`。相对前一篇分析使用的 `7734a9bf`，主线已通过 [#98](unified-business-questions.md) 把历史归属选择接入普通聊天。管理员启用相应试点，客户端支持业务卡片后，用户可以在原输入框选择「按发生时间」或「按观察时点」。新路径在会话占位和范围校验后分流，选中时不经过普通 `AgentService.respond`。沿用旧图只检查普通问答会漏掉它。

| 目标 | 保留的主线设计 | 本次新增 | 成功判据 |
| --- | --- | --- | --- |
| 发现错误数字 | 固定查询评分和陌生业务行集对照 | 独立数值判据、受限角色、单变量数据与故意错误的 SQL | 真实结果与独立答案一致，四种错误都能被拒绝 |
| 发现遗漏条件 | SemQ、既有权限和编译，#98 的卡片与一次性票据 | 普通原句逐项比较，确认后的对象查询另核对实际绑定 | 观察不改答复，生效时明确冲突不进入业务结果查询，未覆盖不计已证明 |
| 发现错误关联 | 有限验键、自动关联依据、语义发布和现有影响检查 | 判别主表样本是否完整，增加管理员全量检查与已发布版本复验 | 样本超限、缺依据、扫描失败不放行自动关联。版本或权限变化不得沿用先前结论 |

三个验证点的成本不同。独立复算放在测试环境，决策核对走内存，关联扫描放在用户明确发起的建模和复验操作中。用户每问一次不会额外执行一份参考 SQL 或扫描全表。没有增加外部模型调用、定时任务或元数据库迁移。

## 2. 独立数字验证

### 2.1 接口和判定顺序

[NumberAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/NumberAudit.java) 属于测试代码。题目准备者先确定列、来源数据集、口径版本、有序或无序和参考行。参考答案由独立 SQL 或人工账本生成，不把产品生成的 SemQ 翻译成参考答案。取实测行时按本人身份从本轮 `resultId` 读取，不能只比较预览。

| 顺序 | 不满足时的判定 | 判定规则 |
| --- | --- | --- |
| 1 | `NO_REFERENCE`、`NO_RESULT` | 无参考或本轮没有可用结果，单列未验 |
| 2 | `UNVERIFIED_BINDING`、`INCOMPLETE` | 血缘未经验证、来源或口径缺失、实际行数不全、截断或额外总计尚未覆盖 |
| 3 | `WRONG_SOURCE`、`WRONG_CALIBER` | 对照声明的数据集与口径，避免两张表刚好有相同数字 |
| 4 | `WRONG_COLUMNS`、`WRONG_ROWS` | 列序须相同。复用 [BindingAudit](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/BindingAudit.java) 的多重集合，按行值保留重复次数。十进制数按数值比较，空值、零、缺列和空结果分开 |
| 5 | `WRONG_ORDER` | 只对明确约定稳定排序的题逐行比较。并列时参考答案应指定次序，未指定次序用无序核对 |
| 6 | `VERIFIED` | 所有适用检查都通过。多轮任务要求每轮都有参考且全部通过 |

[PaymentAuditTest](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/PaymentAuditTest.java) 将真实编译器和 H2 结果与独立账本核对。支付按组织和店号关联，展示键另行唯一化。正确结果为甲店 240 元。少一个键变成两店各 400，漏逐行条件成为甲店 320 和丙店 270，拼接退款明细变成 360，按金额去重则误删同额交易。四种错误只用于检查判据是否有辨识力。

### 2.2 经验复用的回放基线

[ExperienceBaseline](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/ExperienceBaseline.java) 按任务族、根任务和来源批次检查开发、校准和验收材料的隔离。用例清单连同提交、模型、业务时钟、快照、权限与语义版本生成摘要。对照版本和候选版本都用同一份参考，缺少答案和缺少独立依据的轮次仍在分母里。另按根任务计数，全部轮次通过才计一次成功。

参考行由独立账本给出。参考请求预先标注，另核对查询指纹和 SQL 摘要，拦截数字相同却删筛选或改填充值的情况。实际权限、快照或语义版本发生变化时标记为不可比。指定排序时，同值组只在全部指定排序键相同的范围内允许换序。

在 backend 目录运行 `./mvnw -B -ntp -pl bi-app -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ExperienceBaselineTest,PaymentAuditTest,NumberAuditTest,BindingAuditTest test`。从 `bi-app/target/question-eval/experience-ledger.json` 查看合成样本的摘要和分类计数。该产物不包含业务原始行，验收题和逐题成绩仍留在仓库外。

### 2.3 扩展一项业务验收

1. 在独立环境冻结业务时钟、角色、数据、题目、预期绑定及参考计算。建立基准与只改一项数据的变体。新行业盲测和逐题成绩放仓库外。
2. 先记录主线输出，再跑候选。至少区分自然语言全链路、直接 SemQ 和错误结果注入。用真实查询的完整结果核对，保留缺参考和未完成的原因。
3. 参考复算失败时先用同一语义查询定位引擎和底表，再对比解析条件。检查分组和总量两端，不能让正负错误抵销。修复后另建复测记录。
4. [NumberAuditTest](../../backend/bi-app/src/test/java/io/staffos/app/eval/unfamiliar/NumberAuditTest.java) 提供自动建模后指定来源的两轮核对例子。独立门店样本也覆盖组合解析、月末、严格大于、金额小数、空数据、权限隔离与缓存。

此判据不修改原 428 题的评分器。缺乏独立参考行的历史问题保持原评分，不能称其通过了数值验收。

## 3. 逐项检查原文要求

### 3.1 普通对话

[QuestionEvidence](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionEvidence.java) 的 `read` 接口故意没有候选计划参数。使用原问、当前授权目录、业务时钟及已确认上下文提取要求。在唯一可解释的首问上复用 `RuleEvidence`、`BoundRequest`。数字条件另用 `ConditionalText`、`ConditionalLimits` 和当前发布单位解析。无法识别的片段不靠候选计划补齐。

[QuestionCheck](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/QuestionCheck.java) 返回首个处置原因和分项状态。每项初始为 `UNCOVERED`，满足时记 `MATCHED`，有冲突记 `CONFLICT`。同项多证据时保留冲突。未提及与目前不能核实都保留未覆盖，统计时不能把全部未覆盖当成错误率，也不能把它算作匹配。

| 维度 | 核对内容 | 最小反例 |
| --- | --- | --- |
| PERIOD、TIME_ROLE | 比较业务时钟下的主期、粒度、对比及实际日期字段 | 把支付日切换成创建日，换期时漏比较 |
| METRIC、IDENTITY | 目标指标、有效口径的来源与计数聚合 | 把对象去重改成行数 |
| GROUP、MEMBER | 分组是否完整，显式成员、否定、成对条件的逻辑是否保留 | 两个相与的分支被改成两个独立多选 |
| ROW、HAVING、UNIT | 原列门槛、聚合后门槛、比较方向、单位换算后的值 | 原值限制错放到汇总层，万元少乘一万，严格大于改为大于等于 |
| ORDER、FORMULA | 指标、方向、前 N 和适用的比率两端 | 颠倒分母或取消名次时丢掉排序 |
| SCOPE | 可完整还原的换期追问保留既有数据集和运行选项 | 追问扩宽到其他数据范围 |

`BI_QUERY_CHECK` 保持默认 SHADOW。OFF 跳过附加检查。SHADOW 仅计数，ACTIVE 对明确冲突转澄清，沿用既有的核对器异常保护。未覆盖项继续受原权限、解析和编译校验约束。超过 180 个 Java 字符单元时仍检查明显的筛选冲突，但不宣称完成全部原句核对。组合条件的成员值若需要查询才能证实，交给原有受权路径。

[AgentConfig](../../backend/bi-app/src/main/java/io/staffos/app/config/AgentConfig.java) 将同一个检查实例交给对话服务和看板。保留 `bi.question.check` 的汇总，增加 `bi.question.requirement`，标签限定为模式、维度和状态。监控失败不影响处置。记录中不写问句、账号、字段取值和模型响应。

### 3.2 对话里的对象确认

这条路径使用 #98 从原文和补充选择产生的 `Selection` 作为独立要求。由服务器保存，浏览器只持有展示引用。继续复用 `BusinessExplorer` 的权限、选择消费、模型版本与批次检查。确认后，重建查询与临时视图，调用 [BusinessPlanCheck](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/BusinessPlanCheck.java) 核对，最后才执行。

- 统计起止日及汇总粒度和用户确认的一致。按顺序比较指标和默认口径，核对分组维度。
- 关系按正式标识和修订号匹配。发生时归属要求关联窗口绑定事实时间列。观察时归属按 DATE 或 TIMESTAMP 精度核对实际观察值。没有关系时，不将日期角色虚报为已核实。
- 计数器 `bi.question.business.requirement` 独立于普通问数。ACTIVE 遇到冲突使该次计划失效。重新确认必须基于新的有效计划。文字同意不能执行，旧票不得重试。手动高级查询保留自己的校验流程。
- 已确认的选择能防止从卡片到执行时走样，不能证明原句在卡片出现前就已完全读懂。保留分流、否定、缺条件、补充和无效选择测试。

## 4. 自动关联的发布核验与数据变化复验

### 4.1 入口和权限

普通目录浏览和只读分析保持原样。候选分析可在原授权范围内有限验键。管理员核验入口在数据集发布弹窗和「表关系 → 复验已发布关联」。进入编辑器、展开说明和查看发布历史不会自动启动全量扫描。

| 操作 | 接口，均相对 `/api/v1/datasets/{key}` | 行为 |
| --- | --- | --- |
| 普通检查 | `POST /validate` | 保留原草稿接口。自动关联有限复核多读一行，超过 10,000 行不再宣称全部覆盖 |
| 全量检查 | `POST /validate?version=N&full=true` | 只接受服务端保存的草稿和当前记录版本，不接受替代草稿。结果在 `relationAudits` |
| 确认发布 | `POST /publish?version=N&full=true` | 当前请求内重新核验，不能把上一次校验结果回传为凭证。若省略 full，仍走有限复核 |
| 复验正式版 | `POST /relation-audit?version=N` | 读取对应记录的已发布定义并重新扫描，返回逐关联汇总。未发布的改动不参与，不改发布版本 |

`N` 来自数据集编辑接口的 `version` 乐观锁，不是 `publishedVersion`。全量路径要求当前租户管理员且密级 3，复核业务域、来源和表列。非管理员不能用请求参数升级权限。发布仍走原有影响、语义校验和版本管理。核验不接收原始 SQL、表名、金额或用户提供的合格标记。

### 4.2 怎样发现扩行与漏配

[PublicationReview](../../backend/bi-domain/src/main/java/io/staffos/modeling/PublicationReview.java) 共用发布与验证逻辑。[RelationReview](../../backend/bi-domain/src/main/java/io/staffos/modeling/RelationReview.java) 选择适用列，[JoinAudit](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/JoinAudit.java) 对每条自动左关联发出一条有超时的统计 SQL，客户端只取一行聚合值。

1. 复查完整目录、实时主外键及配对方向。已变化或不支持的定义不再作为合格依据。手工关联保留原流程。
2. 分别统计主表和左关联后的行数。有可信非敏感主键时按原生类型整组计数，避免拼接键碰撞。无可用主键时不填身份数，界面明确说明只验证了行级关系。
3. 在目标端按完整非空键组统计命中数。未匹配行包含空键行，空键另列，两个数字不能相加。多次匹配按受影响的主表行计数，重复目标键按组计数，包括当前尚未引用的重复键。
4. 对符合条件、直接绑定、可加、无额外过滤的主表 SUM 核对前后合计。已发布指标另查当前可见默认口径。十进制合计用文本传输，防止浏览器舍入。没有合格指标不虚构对账金额。非敏感技术主键只用于库内计数，不回传原值。
5. 复查记录版本、数据源修订、模型版本、权限摘要和数据版本。变化则冲突，重新加载后再验。无论是否有历史记录，发布和正式版复验都不会读取旧的通过结果。

`PASSED` 仅指本次适用项已核实。键重复、空键、未匹配、扩行、身份数或合计不一致为失败。空表、适用指标全空、未完成或缺凭证保留未知或明确错误。未知和失败均不能授予自动关联发布资格。全量复核面向完整同步、未分段的物理主表，不把有限样本、任意 SQL 数据集或不支持的分段当成完整证据。

### 4.3 变更后的操作

数据更新或收到同步影响通知后，管理员在正式版入口重新核验。对账失败时先定位数据批次和关联角色，核对目标端唯一性及孤儿记录，修复后重新发起。若主键或外键结构已变化，需要重新分析和采用。仅变更业务数据时也要重新读取实际记录，不依赖旧缓存。

复验是主动授权操作，不后台定时扫库，不自动撤销已发布定义。当前结果只代表本次观测。上游静默修改、跨语句并发写入和未登记的批次变化不能仅靠版本号排除。跨关联要求同一批次时采用不可变快照和原有[发布包](w8-business-ontology.md)的冻结校验。关联前后总额相同不能代替财务控制表对账。

## 5. 实施次序与上线条件

1. **先锁住判据。** 固定代码版本、角色、业务时钟、数据、参考行与判定方法。先跑原基线，再引入独立核对。独立新材料封存预测后再读取答案。原题、评分器和已有失败记录保留。
2. **接入观察。** 应用团队先保留 SHADOW，按入口检查分项状态。用完全相同的题集、时钟和目录切换 OFF 与 SHADOW，比较每题回复类型、判定、查询摘要。取数前的检查不发起额外业务查询。
3. **校准拦截。** ACTIVE 独立复跑。逐项分析已有正确题的退化，覆盖换周、换月、跨期、单位换算、按组筛选、金额相同和权限差异。确认前不允许对象结果查询。已证实有误的自动执行必须停止。
4. **启用关联复核。** 同步部署接口和管理端。先在只读副本核对小表、超限表、空表、重复目标、未匹配、版本冲突和逐键配对。管理人员确认扫描成本后再在目标数据源使用。受影响的大表需要管理员全量复核。自动分析、采用建议和发布仍是三次不同的动作。
5. **回退与追踪。** 附加原句核对可切回 SHADOW 或 OFF 并按现有配置重启。对话对象试点按租户独立控制。回退任一开关不改变已发布定义。关联复验无长期授权，发现异常先停止受影响路径，必要时按语义版本治理恢复并重新验键。旧后端不提供完整核验，禁止将旧响应缺字段显示成通过。

### 复核命令

以下均在隔离测试工作副本执行。每种模式用独立目录或在下次运行前将 `bi-app/target/question-eval/` 复制到仓库外，避免覆盖。对照 `rules.tsv`、`nlu.tsv`、`nlu-bindings.tsv` 与 `rules.md`，总分一致仍要检查逐题差异。

```bash
cd backend
./mvnw -B -ntp validate spotless:check checkstyle:check
./mvnw -B -ntp -Dtest=BindingAuditTest,PaymentAuditTest,NumberAuditTest,QuestionCheckTest,QuestionEvidenceTest,PlanVerifierTest,BusinessPlanCheckTest,BusinessTurnApiTest,JoinAuditTest,RelationAuditTest,RelationAuditApiTest,AutoModelerTest,ApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test
./mvnw -B -ntp -DBI_QUERY_CHECK=ACTIVE -Dbi.eval.nlu=true -Dtest=QuestionEvaluationTest -Dsurefire.failIfNoSpecifiedTests=false test
cd ../frontend
npm run check
npm run build
cd ../e2e
npm run check:scenarios
BI_QUERY_CHECK=ACTIVE node scripts/run-cucumber.ts -- --tags '(@auto-model or @business-chat or @query-pilots or @question-conflict or @question-calculations) and not @axe and not @external-model'
```

### 实际回归中的一个反例

在 `d27f23e3` 的规则基线中，428 题有 426 题符合原判据，2 道模糊问题未在前三项命中目标。首次集成时 ACTIVE 将一道「上周」的已验证查询误判为期间冲突，退化为 425/428。其计划采用最近一个完整周并按周分组，实际只有一个时间桶。修复时先检查主期边界相同，再允许恰好一个完整周或月的相同周期分组。跨两个周期、按天细分和用户明确要求其他分组的情况不适用。独立回归用月、周两组不同问法验证，未修改已验证问句或期望。

再次运行后 OFF、SHADOW、ACTIVE 的 `rules.tsv` 与主线逐题一致。组合召回对照使用其独立设置，不能将该成绩替代默认规则结果。具体测试环境和逐项验收材料保留在仓库外。
