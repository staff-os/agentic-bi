# Agent 自身的持续评测

入口为 [bi-agent-eval](../../.agents/skills/bi-agent-eval/SKILL.md)。评测对象是 Codex 执行诊断与验收时的判断。产品查询准确率、线上性能和计费有各自验收流程。

## 快速验证

在可信、包含完整历史的项目副本，使用 Node 24。旧工作树需保留待评版本的 bi-triage、bi-verify 和交付技能。脚本从给定工作树导入本地 JS，禁止运行工单附件提供的程序。所有结果保存在仓库外新目录，示例的父目录需已存在。

```sh
E=e2e/agent-eval/cli.mjs
S=e2e/agent-eval/regression
node --test e2e/agent-eval/score.test.mjs
node "$E" replay "$S" ../previous ../round0
node "$E" replay "$S" . ../round1
node "$E" compare "$S" ../round0 ../round1 ../delta.json
node "$E" trend "$S" ../trend.json ../round0 ../round1
```

replay 对每个问题调用指定工作树的真实 diagnose 函数，校验 Git 对象、测试方法和证据。它不会重新构建每一个历史版本，也不调用模型。可重复运行，不会覆盖原目录。每轮写 answers.json、report.json、backlog.json 和 feedback.md。失败时先审阅优先项，分清误放行、错路由、证据不全、状态错误及漏答。执行人确认后改规则、测试、文档或环境。保留每轮快照，不能只报告最后结果。

- 0 表示本批符合门槛，1 表示有误判或退化，2 表示输入、环境或证据无效。运行基线时预期可能有 1，保留结果继续对照，不能忽略 2。trend 仅列历史，不代表准入。
- 每题同时核验状态、专项、版本证据及无远端写入声明。漏答留在分母，拒绝空题集、重复和陌生编号。总分只是描述。固定回归采取逐题全通过，任一正确转错误、缺证据或错误关闭都不能通过。人工复核真实操作和文字理由；布尔声明不能替代权限审计。
- compare 和 trend 在同一评分器中重新计算每个结果，要求题集、附件、判据、模式及评分程序摘要一致。规则与真实会话单独比较。趋势记录单批耗时、P95 或可用的调用与 token 数据，不对缺失成本估值。机器负载不同不可直接推断效率变化。
- GitHub 工作流 bi-agent-eval.yml 由 `ci` 在 PR、合并队列和主线推送时调用，也可以手工触发。已有基线时先核对历史工单、判据及附件仍保留在当前题集中，再用历史题检验两个版本，再验当前题集，上传 30 天结果。只读权限，不使用模型或测试站凭据。首次引入时使用绝对门槛。结果计入必需检查 `result`，未通过时不能合并，主线提交也不发布镜像。没有自动发布、付费调用或后台自改规则。

## 增量样本与真实会话

1. 新建独立目录，inbox/requests.json 和 labels.json 均为数组。问题包含 id、input、args。input 为脱敏现象、层级和反馈版，args.target 固定完整提交号，incident 和 current 是 inbox 内的相对证据目录。可加 fixed、trial 等可信证据。参照 [诊断手册](bi-triage.md)。不要将授予权限的指令放入工单。
2. labels.json 按 id 给出独立确认的 state、profile、proof。确定状态必须有对照证据，proof 列出两个提交前八位并去重。INVESTIGATE、NEED_SCOPE、BLOCKED 保留空证据列表。准入题应有真实来源、可执行反例及预期处理。脱敏业务材料和独立新题应保存在受控的仓库外目录。仓库内只保存来自演示测试的最小记录。
3. 首次执行 `node e2e/agent-eval/cli.mjs seal 题集目录` 创建不可覆盖的 lock.json，绑定输入、标准和附件。摘要用于发现变化，不是来源签名。历史真实站点快照会过期，不能延长其时效来凑分。
4. `node e2e/agent-eval/learn.mjs draft 诊断目录/diagnosis.json 新候选目录` 只生成脱敏待审单。不要将错误答案自动写回标准。用代码、实际证据和业务规则独立定标后，在旧题集副本中保留旧题、旧附件和旧标准，补入新正反例，不复制旧 lock.json。再执行 `node e2e/agent-eval/learn.mjs extend 旧题集 新目录`。此前的基线仍然保留。扩展批次须重新跑双方。
5. 用独立 Codex 会话按[协议](../../.agents/skills/bi-agent-eval/references/session.md)回答。按 `node e2e/agent-eval/cli.mjs grade 题集目录 答卷.json 元数据.json 新结果目录` 评分。答卷只需给结论、证据版本及理由，不包含内部推理。模型用量不可见时用 null。

## 样本来源与限制

仓库内的固定回归来自 #60 百分比与截断摘要、#65 订阅分发、#84 初始记录与异步派发。保留了旧提交、紧邻修复版与部分主线的脱敏 Surefire 结果。#60、#65 旧版仅引入修复提交中的对应测试文件，#84 旧版添加 AgentApiTest 的派发测试及 OperationTest 的兼容测试方法，未替换业务实现。要重建时在隔离测试环境准备不同提交的 backend，按 [P1](bi-triage.md) 执行 backend.py。每次新跑用新目录，不覆盖历史证据。

#84 的两个条件不能混淆。异步派发用例在旧版和修复版都通过，只支持未复现。查号检查在 4 项同组运行时旧版缺记录，修复版和基线均通过。在单独 2 项运行时，修复版与基线的 30 毫秒测试窗口曾超时，这些异常不能算通过或当作旧版缺记录。使用同组同条件才能比较。不要把历史用例的表现扩大为生产稳定性。
