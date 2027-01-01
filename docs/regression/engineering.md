# 测试基座、CI 与交付工具

接口测试环境、后端并行验证、CI、预检、镜像发布和研发技能。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 跨领域红线与检查

| 红线 | 强制检查 | 仍需审查 |
| --- | --- | --- |
| 租户与权限 | ArchitectureTest、TenantIsolationTest、SharedResultsApiTest | 新错误文案与数据泄露风险 |
| 先确认再取数 | ChoiceReplayTest、QuestionConservationTest | 新入口须证明未确认时查询次数为零 |
| 不写特判 | LanguagePackTest、check-agents.test.mjs | 改写、拆句和无法机械识别的业务专名 |
| 计算口径 | ArchitectureTest、DrilldownTest、MetricApiTest | 新计算入口须核对完整集或明确限制 |
| 敏感内容不入库 | gitleaks、check-agents.test.mjs | 未登记材料、业务原文、二进制和改写的内容 |
| 测试隔离 | test-server.test.ts、deploy-test.test.mjs | 仅靠审查确认新增依赖采用隔离库及回环替身 |
| 契约与快照 | ApiContractTest、CompilerSnapshotTest、java-check.test.mjs | 核对预期差异与可空语义 |

运行 `node --test scripts/check-agents.test.mjs` 和 `node scripts/check-agents.mjs`。每条红线须唯一对应一行，检查列要列出有效测试或标明「仅靠审查」。在测试机的预检环境设置 `BI_BLIND_FINGERPRINTS` 指向仓库外的摘要清单。配置后清单缺失、为空、格式不合法、匹配封存文件或问句时均阻断，只报告文件位置。公开 CI 仅使用仓库内规则。

## 红线与检查手段

[跨领域红线](../../AGENTS.md#3-跨领域红线)目前由下列检查强制执行。新增红线时在这里补一行，没有自动检查的写明“仅靠审查”。“部分”表示只覆盖已写的用例，新入口仍须人工核对。

| 红线 | 检查 | 程度 |
| --- | --- | --- |
| 为用户执行的代码读取租户视图 | ArchitectureTest | 充分 |
| 管理员不跨租户，提示不带出其他租户的名称 | TenantIsolationTest | 部分 |
| 结果只能由所有者读取 | SharedResultsTest、SharedResultsApiTest | 充分 |
| 不忽略条件，不擅自增加限制 | QuestionConservationTest | 覆盖单轮问句的模型结果。追问和数据集选择只有各自的用例 |
| 确认前不执行结果查询 | ChoiceReplayTest | 部分 |
| 词表放入语言资源 | LanguagePackTest | 充分 |
| 不按题号、原句、业务专名写分支 | LanguagePackTest，检查固定题号和较长问句 | 部分 |
| 冻结题集、标注和期望不按结果修改 | 无 | 仅靠审查 |
| 贡献度、合计和试算读取全部行 | QueryRowsTest、ArchitectureTest、DrilldownTest、MetricApiTest、VerifiedQuestionServiceTest、DashboardRowsTest | 部分 |
| 凭据不入库 | gitleaks，推送前和 CI 各执行一次 | 充分 |
| 业务行、模型权重、盲测题目与成绩不入库 | 预检比对外部盲测材料摘要 | 部分 |
| 会话原文不进入信号、候选、审计或外部索引 | LearningApiTest、SettlementCardApiTest | 部分 |
| 测试不连接真实供应商或收件人 | 无 | 仅靠审查 |
| 接口与 SQL 快照先审阅差异 | ApiContractTest、CompilerSnapshotTest | 充分 |
| 可空访问器先取局部变量 | SpotBugs，提交前由 `scripts/java-check.mjs` 执行 | 充分 |

`QueryService` 的 `execute`、`answer` 和 `probe` 只返回预览行。读取它们的类都登记在 ArchitectureTest 的 `PREVIEW_READERS`，新增前先确认结果只用于展示，或没有分组、只返回一行合计。已登记的类内部是否用预览做了计算，仍须人工核对。

`scripts/no-new-violations.mjs` 与主线比较各类写法的数量，只减不增。调整其中的规则时运行 `node --test scripts/pre-pr.test.mjs`。

前端需要类型信息的 ESLint 规则只检查产品代码。已有的类型断言按文件登记在 `frontend/eslint-suppressions.json`，超出登记数量即失败。删除断言后 ESLint 会提示登记多余，在 `frontend` 运行 `npm run lint:prune` 更新。不得用 `--suppress-all` 或手工调高数量放行新断言。

## 接口测试环境

接口测试默认继承 `ApiTestSupport` 复用 Spring 环境。需要单独修改元数据的测试可继承 `IsolatedApiTestSupport` 并指定独立 H2 元数据库，测试类结束即释放环境。禁止关闭组件初始化或共用可变元数据来缩短检查时间。问数评测可加 `-Dbi.eval.workers=1` 串行核对逐题结果。

## 后端全量验证

后端本地全量验证可在根目录运行 `node backend/verify.mjs`，或在 `backend/` 运行 `./mvnw -B -ntp verify`，均覆盖根目录 AGENTS.md 的后端快速门禁和本地测试，无需重复运行。CI 使用标准 `verify -Pci`。新增模块、调整 Maven 执行 ID 或增加门禁时同步核对[并行检查](../design/backend-verification.md)与标准生命周期。新增 `io.staffos` 之外的 Java 包时同步调整 JaCoCo 的 `prepare-agent` 插桩范围。

## CI 工作流

修改 `.github/workflows/ci.yml` 时执行 actionlint 和 YAML 检查。按[分组验证说明](../design/backend-verification.md#github-actions)核对各模块的测试、覆盖率和 Docker 用例，以及浏览器各片的场景并集与重复项。新增必须通过的任务时，同时加入 `result` 的 `needs` 和 `REQUIRED`。调整报告产物的名称或路径、修改 `scripts/ci-evidence.mjs` 时，运行 `node --test scripts/ci-evidence.test.mjs`，并用一次真实 CI 的报告核对：完整报告通过，去掉一个必验测试报告或一个浏览器分片后失败。计时从工作流创建到 `result` 完成。

修改 [Maven 依赖缓存或下载重试](../design/backend-verification.md#github-actions)时，核对两次运行：主线推送后各组缓存已保存，随后的 PR 命中对应 `scope`，且 `installed` 目录没有进入缓存。

## 预检并发

修改[预检并发](../design/pre-pr.md#并发和耗时)时，在同一测试机对照完整检查的逐项结果。前后端本轮构建成功才可启动浏览器，打包成功不能代替测试成功，晚返回的失败必须阻断交付。浏览器分片须经 `loopbackOnly` 与宿主网卡隔离：同机容器增删网卡会让 Chromium 丢失样式表，进度条等无文字元素高度变为 0，表现为偶发不可见，不得改用重试或加长超时。后端多进程只允许在 clean 的 CI 副本中追加本轮探针数据，复核各模块的 Surefire、Docker、JaCoCo、SpotBugs 和浏览器分片并集。

新增或升级测试数据库容器时，[数据目录放在内存](../design/backend-verification.md#预检并行模式)，并核对新镜像的数据路径与运行用户。不得改为跨测试类或跨预检复用容器。

## 提交前 Java 检查与 PR 规模

修改 `scripts/java-check.mjs` 时运行 `node --test scripts/java-check.test.mjs`，并在一个后端模块里临时写入“先判空再重复调用可空访问器”，确认命令失败且指出正确行号，删除后恢复通过。调整分析范围时，用历史提交 `a1d2cf26` 与完整分析对照，两者都应报出同样的 14 条。读到的条数必须与报告里的 `total_bugs` 一致，报告缺失、残缺或格式变化都要报错，不能当作没有问题。修改 `scripts/pr-size.mjs` 时运行 `node --test scripts/pr-size.test.mjs`。

## 测试环境部署

修改 `scripts/deploy-test.mjs` 或 `deploy/test` 时，在 Linux 运行 `node --test scripts/deploy-test.test.mjs`，并在测试机实跑部署、升级、验收失败自动恢复和手动回滚。故障演练要让新版本改动数据后再失败，确认版本和数据都已恢复。不得影响测试机上的其他环境，不得输出密钥。

部署业务探针还须验证实际运行镜像、首页摘要、角色反例和独立计算的临时文件金额。保留首次失败和恢复后的探针结果。原版本复验失败时保留恢复点。测试机上其他 Compose 项目引用的提交镜像标签不得被当前项目清理。

回滚切到旧版后中断时仍须由当前工具读取恢复点。覆盖验收账号创建后中断的再次运行，以及镜像 ID 匹配但运行镜像的源码提交标签错误的情况。

## 自动交付

修改 `scripts/deliver.mjs` 时运行 `node --test scripts/deliver.test.mjs`，并对一个开放和一个已合并的 PR 只读核对 `live().read()` 的结果。覆盖起步时已落后、合并后中断再执行、同一提交重复申请复审三种情况。必需检查没有上报、审查对应旧提交、合并状态未知都只能继续等待，不能当作通过。

交付回执覆盖同提交检查、合并树的文件内容与模式、改名和删除，以及该合并提交对应的主线 CI 和 API、Web 镜像摘要。使用 `--inspect` 只读核对真实 PR 的开放和合并状态。

对已配置的测试机运行 `node scripts/deploy-test.mjs evidence`，检查部署中、恢复中、日志改动、实例重启、首页变化、证据过期和非目标版本。回执只为与合并提交和两份发布镜像均一致的有效验收标明已验证。

## 预检、钩子与 Maven 预取

调整快速预检的范围时，先确认移出的检查已计入 CI 的 `result`。密钥扫描必须留在推送前。CI 无法验证检查脚本自身的改动，这类路径须保留在 `plan` 的完整预检名单里。

修改 `.githooks/shared-pre-push` 后重新执行 `--install-shared`，已安装的副本不会自动更新。修改预检、钩子或 Maven 预取时运行 `node --test scripts/pre-pr.test.mjs`、`bash scripts/prepare-maven.test.sh` 和测试机全量预检，核对失败拦截、测试机 `flock` 串行排队（快速与完整预检分开排队）、动态端口分配与释放、`origin/main` 漂移判定（无冲突放行、同文件/冲突/门禁变更阻断）和分片并集。

## 镜像发布与部署

**镜像发布与部署**：修改 `.github/workflows/publish-images.yml`、`Dockerfile` 或部署 Compose 时，检查 Actions 语法、Compose 变量展开及前后端版本一致性；修改发布门禁时另跑 `node --test scripts/publish-gate.test.mjs`，ci 未通过、只有一份镜像或较早提交晚完成时都不能移动 `main` 标签。保留独立体验 `web` 与平台部署 `web-platform` 的 Nginx 配置区别。运行环境与验证边界见 [镜像发布说明](../design/container-publishing.md)。

## 技能副本

技能源稿在 `.agents/skills`，`.claude/skills` 由脚本生成。修改技能后运行 `node scripts/sync-skills.mjs` 和 `node --test scripts/sync-skills.test.mjs`，不要直接改副本。预检和 CI 会核对两边一致。

## 并行交付与审查门禁

按目标并行交付见 [bi-delivery](../../.agents/skills/bi-delivery/SKILL.md)。修改 PR 审查门禁时运行 `node --test scripts/codex-review.test.mjs`、actionlint 和 YAML 检查，按[交付说明](../design/codex-delivery.md)核对真实提交状态。审查工作流只读主线脚本，不得执行候选代码。

## 无人值守工单

无人值守工单按 [bi-unattended](../../.agents/skills/bi-unattended/SKILL.md) 处理。默认一次 drain 后退出，模型只提出本地候选。执行器变更须跑 python -B -m unittest discover -s scripts/bi_worker，真实构建限定在测试环境。

## Agent 评测

改动 Agent、诊断或验收判据时使用 [bi-agent-eval](../../.agents/skills/bi-agent-eval/SKILL.md) 的固定回归，保留旧题与独立反例。按[评测说明](../design/bi-agent-eval.md)区分规则回放、真实会话及未复现，出现退化不得以总分替代单项核验。

## 报障与验收

截图报障、诊断和同类排查使用 [bi-triage](../../.agents/skills/bi-triage/SKILL.md)，先核对角色、提交、实际部署和反例。验收前查 [bi-verify](../../.agents/skills/bi-verify/SKILL.md)，按[验收说明](../design/bi-verify.md)记录修复前后与未测范围。新增、调整 E2E 路径须同步[功能地图](../../.agents/skills/bi-verify/references/map.md)，在 e2e 执行 `npm run check:scenarios`。模拟网关与真实 StaffOS 登录分别报告。

登录、导航、提问和读取回答只在 `e2e/verify/pages.ts` 实现一次，Cucumber 步骤、验收命令和对照程序都调用它。修改它、`drive.ts` 或 `e2e/support/test-server.ts` 时运行 `npm run check:scenarios` 和 `node --test support/test-server.test.ts`，再用 `drive.ts` 实际走一遍 open、ask、choose、cleanup，确认清理后没有残留进程。对照程序新增引用的文件须加入 `evidence.mjs` 的 `PROBE_FILES`。

## 每周巡检

`scripts/patrol.mjs` 只读 Git 和 GitHub，每周一由 `patrol.yml` 运行，不改代码、不发评论。修改时运行 `node --test scripts/patrol.test.mjs`，并用 `--days 14 --until 2027-01-02T00:00:00+08:00` 复查：「转换时丢失语义」和「部分数据当作全部」必须都在，后者须含 `a7ef3316`、`aa76fdef`、`c8e2da78`。有数据取不到时退出码为 2，报告开头会注明，不得当作没有问题。分类或返工判据变化后，重新生成[每周交付指标](../design/delivery-metrics.md)的全部记录。
