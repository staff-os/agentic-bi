# W9.1 详细设计 · 月度目标、版本和发布

[联合计划 C](p0-delivery-design.md) · [消费方 W9.2](w92-goal-progress.md)。所有表、服务和接口均为建议新增。

## 1. 业务定义和权限

一份计划表示同一租户、计划场景、指标、组织体系和业务月份下的一组月度目标。首期场景为 `OPERATING`，币种为 CNY，输入和存储基础单位为元，界面可明确换算为万元。预算仅覆盖金额目标导入和版本比较。费用逆向指标、外币、多个模拟方案、滚动财年和复杂预算填报流后置。

- 指标要求已发布、可见、正向、原子可加 SUM，有明确日期字段和单位。禁止临时投影、个人口径、比率、去重、快照、跨源和无法核实组织归属的来源。绑定时固定口径 ID、数据集定义摘要、日期字段、组织维度键、业务时区和归属规则。执行时重新验证权限和兼容性。
- 组织使用稳定编码，按字符串保留前导零，不能用显示名对齐。首期使用已发布的组织目录快照或经管理员确认的业务维度编码映射。一个批次一个组织体系版本，固定父子边和覆盖范围。用户所在部门不自动等于经营组织。只支持一层父子分解，禁止循环、重复归属和跨版本混用。
- 权限取“可操作角色 ∩ 计划授权 ∩ 指标与组织可见范围”。建议沿用管理员、数据管理员和 `finance_reviewer`，增加计划读者的用户/组授权。创建者及参与编辑者不得审自己的稿，管理员也无例外。审核仅在覆盖全部待审计划行时开放，受限读者只可查看完整授权行。不向下级暴露父级余额、其他行数量或导入错误值。

| 操作 | 建议主体 | 额外约束 |
| --- | --- | --- |
| 建立计划、变更授权 | 租户管理员 | 授权不扩大业务数据范围，不可跨租户。变更立即影响访问 |
| 导入、编辑、提交 | 获授权数据管理员或管理员 | 需整份计划管理范围，保留本轮所有编辑者标识 |
| 批准、驳回 | 获授权财务复核人或管理员 | 不参与该修订的创建、编辑及提交，审核时重新核验绑定 |
| 确认发布、撤销执行 | 获授权的计划发布人，首期为管理员 | 独立审核已通过，发布和审核为两个操作。发布人不得修改已批内容 |
| 阅读和比较 | 明确获授权的读者 | 逐组织检查。不能从限制后的列表重建整体目标 |

## 2. 存储模型

在 bi-domain 增加 `io.staffos.goal` 纯领域对象、校验和时间线。bi-app 增加应用服务、事务仓储、审计和控制器。采用当前元数据库与 Flyway，新增迁移由 C 线集中维护，主线现有最高版本 V54，合并时重新检查编号。下表的主键、外键、唯一约束和索引均包含 tenant，引用不能只靠应用过滤。

| 表 | 主要键与字段 | 不变量 |
| --- | --- | --- |
| goal_plan | plan_id，scenario，month_start，metric_key，org_system，zone，currency，lock_rev，head_event，open_rev | 唯一 (scenario,month_start,metric_key,org_system)。月首 DATE，整条计划锁定写入，不能通过改组织版本或单位绕过唯一性 |
| goal_revision | plan_id + rev，base_event，kind，state，workflow_rev，caliber_id，dataset_ref，binding_digest，org_rev，source_batch，content_digest，creator，submitted_by，approved_by，reason | kind 为 SET 或 WITHDRAW。rev 单调递增、允许跳号。内容一旦提交不可变，修订使用新 rev，工作流采用独立乐观锁 |
| goal_line | plan_id + rev + org_id，parent_id，amount DECIMAL(24,2)，coverage_kind，org_binding_ref | 非负，唯一，父级额与子级额分别存，不能一起求和。没有行表示未配置，0 是真实目标 |
| goal_org_member | plan_id + rev + org_id + member_id，dimension_value_ref | 组织绑定映射到实绩叶级稳定编码，父级覆盖集独立完整。兄弟集不重叠，子集属于父集，未分配组织也可在父范围中 |
| goal_curve | plan_id + rev + org_id + business_date，planned_cumulative DECIMAL(24,2) | 可选，存在则当月每日一行累计值，非负单调不降、月末等于月目标。缺日整条曲线拒绝，不插值 |
| goal_event | plan_id + event_no，rev，kind，published_at，effective_at，actor，decision_ref | 每修订最多一条发布事件，按发布顺序追加。索引 (plan_id,effective_at,event_no)。不修改既有事件 |
| goal_review | plan_id + rev + seq，operation，actor，at，reason_code，workflow_rev，content_digest | 追加记录编辑者、提交、审核、驳回和发布。审计不记录金额、文件内容或业务明细 |
| goal_grant | plan_id + principal_type + principal_id + org_id + permission，expires_at，rev | 稳定主体引用，读时重查组和有效期。与组织树变更冲突时默认拒绝 |
| goal_request | actor + operation + idempotency_key，payload_digest，resource_ref，created_at，expires_at | 同键同内容返回已有引用，异内容冲突。至少保留 24 小时，过期仍受持久业务唯一约束保护 |

同一计划一个可编辑或在审候选。逻辑上以 `open_rev` 指针约束，跨 H2 和 PostgreSQL 使用条件更新与唯一键，不依赖仅一种数据库支持的部分索引。创建迁移要可安全重试，列类型、约束和索引均需核验，不能用跳过异常代替结构检查。禁用功能后保留已发布历史。

**并发与导入细节。** 拟使用 `UPDATE goal_plan SET open_rev = ?, lock_rev = lock_rev + 1 WHERE tenant = ? AND plan_id = ? AND lock_rev = ? AND open_rev IS NULL` 抢占候选。受影响行数不为 1 时回滚整笔事务。提交、审核、发布使用当前 workflow_rev 和预期旧状态做条件更新。锁顺序固定为计划头 → 候选 → 事件与回执。相同幂等键并发冲突由唯一约束收敛，失败事务回滚后重新鉴权并读取已提交回执，不复用旧响应正文。预检引用建议单独短期保存，确认时重传原文件并重算摘要，取消或到期仅回收引用。使用空计划头时 head_event 约定为 0。

## 3. 导入与调整

1. 管理员从候选目录选择实际指标、组织映射、月份和单位。服务端生成模板，首期支持 UTF-8 CSV，建议上限 5 MB、10,000 行、单次一个月。计划头在表单指定，行列为 `orgCode,parentCode,amount`。曲线另用 `orgCode,date,cumulative`。不支持公式、科学计数、千分位和隐式单位转换。
2. 预检只读，按行号返回字段和原因码。校验空键、重复键、编码前导零、精度溢出、负数、孤立父级、越权、组织版本、共同币种和曲线。单个错误阻止整批落地。不回传其他租户的原值。解析与写入使用同一规范化函数，去除文件 BOM，拒绝不可见控制字符。
3. 按组织编码排序并序列化规范金额、曲线、绑定和月份，生成内容摘要。预检返回有效期 10 分钟的确认引用，绑定当前用户、计划修订、摘要与权限版本。确认时重新校验同一文件与上下文，原文件不作为长期业务存储。重复内容提示已有版本。确需恢复旧版本时必须明确引用旧修订、填写理由并重新审核。
4. 将父级目标与直接子级合计比较。合计超过父级时拒绝，少于父级时单列未分配金额，确认后允许发布。未分配金额没有自动对应的实绩，不得编造下级组织。父级缺计划时不能把若干子行自动称为全体目标。
5. 批次号为租户内不含敏感信息的来源引用。普通日志只留错误码与计数。临时解析结果过期或取消后不可确认。并发重复提交只能有一份成功结果，不在数据库事务中进行跨源长查询。

## 4. 状态机与历史时点

| 当前状态 | 命令 | 结果 |
| --- | --- | --- |
| 无候选 | createRevision / adjust / restore | 完整复制或创建 DRAFT，记录当前 head_event 与新 rev |
| DRAFT | edit / validate / submit | 编辑递增 workflow_rev 并使旧校验失效。提交校验、摘要与权限都有效才进入 SUBMITTED |
| SUBMITTED | approve / reject / recall | 独立审核到 APPROVED 或 REJECTED。提交人可在审核前撤回为 CANCELLED |
| APPROVED | publish / cancel | 重验成功写 PUBLISHED 和发布事件。取消未发布版本不影响当前生效版本 |
| 已发布 | adjust / withdraw / restore | 创建另一份候选，原事件不变。撤销为 WITHDRAW 事件，同样需要独立审核与发布，须指向当前有效修订 |

驳回和取消均保留历史，继续修改从原内容生成新稿。撤销后进入“当前无有效目标”，不自动回到上一版。恢复旧版需新草稿。

**时间选择规则**：月份按计划时区计算，发布时间由服务器生成并存 UTC。首期仅支持确认发布后立即生效，`effective_at = published_at`。调整允许月中发布，不能回填发布时点。版本按 (effective_at,event_no) 递增，起点包含、下一事件起点不含。禁止将未来生效或追溯生效作为首期隐藏能力。

- ORIGINAL 取查询知识截止时点之前含该时点的首次 SET，撤销后仍可查原版，但标注历史状态。
- CURRENT 以本次读取开始时刻为上界，取同时满足发布时间与生效时间条件的最后事件，遇 WITHDRAW 返回未配置。
- AS_OF 需要带偏移的时间戳且不晚于当前时刻，筛选 `published_at <= asOf AND effective_at <= asOf` 后按上述顺序取最后事件。先选事件再解释类型，不能先丢弃撤销事件。
- 指定计划月与历史查询时点是两个字段。若问题问“当时的原计划”，ORIGINAL 同样受当时的知识截止限制。所有选择器都以当前权限读历史，绝不回放旧权限。

发布事务锁定计划头，核对 expectedRev、expectedHead、候选指针、批准摘要、授权、组织快照和指标绑定。任何一项改变返回 409，要求重验或重新提交。写事件、更新头、释放候选、写审计和幂等回执同事务完成。并发审核和发布通过条件更新受影响行数判断胜者。重复幂等请求先验当前权限，再核对摘要并返回同一引用。

## 5. 接口与前端

拟设前缀 `/api/v1/goals`。所有写请求使用 `Idempotency-Key`，关联已有对象的写请求带 `expectedRev`，表示工作流修订，发布另带 `expectedHead`。响应分别返回 planId、revision、workflowRev、headEvent。身份一律从服务端取，不接受调用方指定租户或审批人。

| 方法与路径 | 输入 → 输出 |
| --- | --- |
| GET /candidates、GET /plans | 过滤后的可选指标、组织和目录。限制后分页，不泄露不可见总量 |
| POST /plans、PUT /plans/{id}/grants | 创建计划头与首个管理授权。授权变更使用计划头 lockRev |
| POST /plans/{id}/imports/preview | multipart 文件与可选曲线 → 校验摘要、错误列表、未分配项、确认引用 |
| POST /plans/{id}/revisions | 导入确认引用或 sourceRev、kind、reason、expectedHead → 新稿。首次无工作流修订，使用计划 lockRev |
| PUT /plans/{id}/revisions/{rev} | 原子替换草稿行与曲线，复用预检校验，不允许部分保存 |
| POST /plans/{id}/revisions/{rev}/{command} | command 限 validate、submit、approve、reject、recall、publish、cancel。按状态机校验 |
| GET /plans/{id}/revisions/{rev}、GET /plans/{id}/events | 有权查看的修订或审计时间线。草稿仅管理参与人可见 |
| POST /resolve | planId、orgId、selector、可选 asOf → 仅返回有权查看的目标及版本依据。内部 ResolvedGoal 另含不可外传的范围证明 |

错误遵循现有 BiException 结构。格式错误 400，状态变化、重复键异内容或预检失效 409，已知操作无权限 403，敏感对象无权或不存在统一 404。示例见 [契约](examples/p0-contracts.json)。界面在指标治理下增加“经营目标”，列表显示月份、范围、状态和生效版本。详情分为计划行、版本对照、审核记录。草稿与生效版并列标明，调整前展示哪些组织金额或口径改变。前端按 [设计系统](../../DESIGN.md) 和 [表单规范](../../frontend/AGENTS.md) 实现，错误可定位行列，键盘能完成审核，不能只用颜色表示生效状态。

## 6. 验收

- 空库及存量库升级、重复初始化、两租户同编码、用户组过期、撤权后按旧幂等键重放、审批人也是早期编辑者、双节点发布竞争、事务中断后重试。
- 月末跨时区、发布前一瞬和发布瞬间、同一时间戳多事件、撤销空档和恢复后原版不变。
- 精度超过两位、重复组织、空状态、超分配、未分配、组织换码、指标跨版、曲线缺一天、低权限只见本组织。所有导入失败必须证明没有部分行写入。
- D 线首日即可用 [示例选择器](examples/p0-contracts.json) 开发，G2 起替换为真实事务服务。读者只拿到授权结果，不能通过 API 返回内部权限摘要。
