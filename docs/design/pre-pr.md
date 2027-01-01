# PR 前自动检查

[交付流程](codex-delivery.md)在授权推送、建 PR 时使用这个入口。每次推送分支都核对候选提交，创建 PR 前再核对 GitHub 上的分支。推送前只做几分钟内能完成的快速检查，单元、数据库和浏览器测试由 [CI](backend-verification.md#github-actions) 执行，`result` 和独立的审查状态通过后才能合并。

## 一次配置

在受信任的项目工作树根目录执行。把 `bi-test` 换成已授权、支持免交互 SSH 的隔离 Linux 测试机别名。只交付本人审阅过的分支，不在有生产权限或存放业务凭据的机器上运行外部贡献代码。工具会将 HEAD 可达的完整 Git 历史传到测试机，测试机无需 GitHub 令牌。

```bash
node scripts/pre-pr.mjs --install-shared bi-test
```

每个克隆只需执行一次，现有和以后新建的工作树都会生效。命令把 [shared-pre-push](../../.githooks/shared-pre-push) 复制到共享的 `.git/hooks/pre-push`，并把 `bi.preprHost` 写入仓库级配置，可以重复执行。

- 分支带有 `.githooks/pre-push` 时执行该分支自己的预检。旧分支没有这个文件，推送分支会被拒绝，需先合并最新 origin/main。删除分支、推送标签不受影响。
- 以前用 `--install` 写入的 `core.hooksPath=.githooks` 会让 Git 忽略共享入口，安装时自动移除，改由共享入口转交。工作树的 `.githooks` 里另有自己的钩子时保留原设置，并提示该工作树未覆盖。
- 已有其他钩子，或在用户级、仓库级自定义了 `core.hooksPath` 时停止安装并保留原配置。手动串联 pre-push，为两个入口各传一份原始标准输入。
- 只想让单个工作树使用另一台测试机时，在该工作树执行 `node scripts/pre-pr.mjs --install 测试机SSH别名`，它的设置优先于共享配置。该方式需要启用 extensions.worktreeConfig。
- 停用共享入口时，删除 `git rev-parse --git-common-dir` 下的 `hooks/pre-push`，再执行 `git config --file 该目录/config --unset bi.preprHost`。

测试机的临时目录必须可执行脚本。测试机需 Git、Node 24、npm、Python 3、JDK 21、Bash、flock 和 unshare（util-linux）、ip（iproute2）、unzip 或 tar、Docker、Chromium 系统依赖、yamllint 1.35.1、codespell 2.4.1、Gitleaks 8.28 和 actionlint。可在测试账号的 `~/.config/bi-pre-pr/env` 设置 PATH、JAVA_HOME、Maven、Playwright 缓存路径，以及可选的 `BI_PRE_PR_LOCK`（默认 `$HOME/.cache/bi-pre-pr.lock`）和 `BI_PRE_PR_LOCK_TIMEOUT`（等待锁超时秒数）。不要写入令牌。每次使用新的临时目录和动态分配的空闲回环端口，不复用旧服务、JAR、dist 或浏览器报告。

## 使用

```bash
# 提交前快速发现文本、基线违规、改动规模、交付脚本和后端空值错误，不跑业务测试也不签发通过记录
node scripts/pre-pr.mjs --quick

# 提交候选、同步最新 main 后按整个分支的改动范围检查，省略参数也使用自动模式
node scripts/pre-pr.mjs --auto

# 主动执行完整预检，适合高风险改动或 GitHub 不可用时
node scripts/pre-pr.mjs --full

# 获准推送和建 PR 后执行，正文保存在仓库外
git push -u origin HEAD
node scripts/pre-pr.mjs --create "变更标题" ../pr-body.md
```

- 发起新预检前会加本地仓库锁同步 `origin/main`（避免多工作树并发 `git fetch` 争锁），要求当前 `HEAD` 已包含最新主线，暂存区、工作区和未跟踪文件均干净。遇到冲突先处理，不自动改写提交。删除和标签推送不触发分支预检，混合推送中出现非 `HEAD` 分支则停止。
- 改了后端代码时，`--quick` 会编译改动的模块，检查改动文件的格式，并对改动的包运行 SpotBugs，约一分钟，使用 `JAVA_HOME` 指向的 JDK 21。也可以单独执行 `node scripts/java-check.mjs`。最常见的命中是对同一个可空访问器先判空再调用一次，改为先取局部变量再判空使用。
- 一个 PR 新增的产品代码上限为 1000 行，测试、文档、生成文件和删除的代码不计入。超过时拆成可以分别评审和回滚的 PR。确实不能拆分时，在任一提交信息末尾单独写一行 `Large-Change: 原因`，原因会随合并提交保留。`--quick` 还会计入尚未提交的改动，预检和 CI 只看已提交的内容。
- 获准推送和建 PR 后，可用 `node scripts/deliver.mjs "变更标题" ../pr-body.md` 一次完成预检、推送、建 PR，并等待检查和审查。加上 `--merge` 时会在通过后合并，再核对主线检查和镜像发布，只在获准合并时使用。说明见[自动交付](codex-delivery.md#自动交付命令)。
- 显式 `auto` 和 `full` 总是重新运行，`full` 的通过报告也可供推送和建 PR 使用。钩子和建 PR 命令优先复用同一测试机、同一候选的最新成功报告。若预检期间或复核时 `origin/main` 仅做无冲突快进推进，且未修改当前分支触及的同名文件，也未修改门禁、构建或静态检查定义（含工作流、预检脚本、`config/`、`backend/verify.mjs`、`pom.xml` 及前端/E2E 构建与检查配置），则允许保留或沿用本次通过结果（合并前仍由 GitHub 同步主线与必需检查把关）；出现合并冲突、同文件改动、上述门禁或构建配置变更、非快进变更或候选提交变化时均拒绝放行并要求同步主线重跑。推送失败应先查原始失败任务，修复后重新检查。
- 仅在 GitHub 账号为 staff-os、远端功能分支与候选匹配且主线满足上述一致或安全推进条件时，建 PR 命令才会复用同源开放 PR 或创建到 staff-os/agentic-bi 的 main。新 PR 正文自动追加预检类型、候选与基线（若主线已安全推进会一并标注），快速预检会写明其余测试以 CI 为准。已有 PR 不会被覆盖。正文需自行列出专项、跳过和风险。
- 本地钩子无法接管网页创建、直接调用 gh 或 API、未安装的克隆以及显式绕过钩子的操作。Codex 交付必须走上述入口，GitHub 的必需检查继续独立把关。不要把本地报告视为服务端授权。
- 报告位于 `git rev-parse --absolute-git-dir` 下的 pre-pr 目录。按时间和 SHA 留存，latest.json 指向最近一次正式检查的内容。控制台有具体命令的输出，机器报告保存步骤、耗时、计划、跳过项、后端类和浏览器场景。执行环境、SSH 或构建失败均不放行。

## 检查范围

`--auto`、推送和建 PR 按累计改动选择快速检查：

| 累计改动 | 快速预检执行 | 由 CI 执行 |
| --- | --- | --- |
| 所有改动 | 文本、协作指南体积与引用、技能副本一致性、与主线相比的新增违规、新增产品代码规模、交付脚本、YAML、拼写、Actions、提交区间密钥扫描 | 同左 |
| backend、config | 全部模块及测试的编译，改动文件的格式，改动目录的 Checkstyle 和 SpotBugs | [完整后端验证](backend-verification.md)、覆盖率、真实 Docker 测试、SQL 与 OpenAPI 快照 |
| frontend | 锁文件安装、生产构建（含类型检查）、ESLint、格式 | 左列及单元测试 |
| e2e、bi-verify 技能 | ESLint、类型、场景绑定 | 左列及服务启动测试 |
| backend、config、docs/api、技能、E2E、无人值守执行器 | [固定评测](bi-agent-eval.md)、旧题保留与逐题比较、执行器单测 | 固定评测 |
| 任意改动 | 不执行 | 默认浏览器套件的八个分片，并对比默认清单与实际执行场景 |

密钥扫描必须在推送前完成，仓库公开，推送后再发现就已经泄露。

下列改动会影响检查本身，或只有在测试机上才能提前验证，自动改为完整预检，执行上表两列的全部检查。`--full` 对任何改动都执行完整预检：

- `.github`、`.githooks`、预检与 Maven 预取脚本、`scripts/ci-evidence.mjs`、`backend/verify.mjs`
- `e2e` 的脚本、公共支持代码、依赖与运行配置
- 使用数据库容器的测试：RealDatabaseTest、DirectSourcesTest、Postgres 开头的测试类

完整预检的浏览器以 Gherkin 源文件和行号对照默认清单与实际分片。按每份报告的 astNodeIds 查找普通场景或场景大纲的示例行，缺少对应节点时可用报告直接给出的行号。无法定位、重复或遗漏都阻止放行。

浏览器默认不启用真实模型与无障碍专项。按 [AGENTS.md](../../AGENTS.md#4-按改动范围读取回归规则) 列出的未覆盖项和 [docs/regression](../regression/) 的领域规则另补角色、数据库、语言、历史评测和专项验收。诊断题回放不能替代真实会话。检查工具不自动刷新契约、不修改代码、不申请审查、不合并和部署。

## 并发和耗时

多路预检到达同一测试机时，先接收各自的源码包到独立临时目录，再通过 `flock` 串行排队执行（进程异常退出或连接中断时由内核自动释放锁），避免并行打满测试机资源或并发写共享缓存。完整预检与快速预检各用一把锁（后者在锁文件名后加 `.quick`），快速预检不必等待正在运行的完整预检，同类之间仍依次执行。

快速预检在公共检查通过后，并行执行命中的后端、前端、E2E 检查和评测。以下各段说明完整预检。

公共检查通过后，后端验证、前端、浏览器准备和按需评测并行执行。前端按 `npm ci → npm run build → npm run check` 排列，两个 TypeScript 编译步骤不会同时写同一增量文件。

后端整个打包步骤成功后通过进程消息确认 JAR 就绪。编排器还要收到前端构建成功、浏览器准备完成并核实两份产物，才会启动八个分片。分片可与测试和静态分析重叠执行。每片在只有回环网卡的独立网络命名空间中运行，避免后端 Docker 测试或同机其他容器增删网卡时，Chromium 以 `ERR_NETWORK_CHANGED` 中断请求、页面缺少样式。非 root 账号需允许创建用户命名空间，创建失败时该分片直接失败。每片在启动前动态向系统申请 4 个互不重复且 IPv4/IPv6 均空闲的回环端口（并在释放探测句柄后再启动服务），空闲时领取下一片。分片失败仍会汇总其余结果，所有已启动任务退出后才清理副本。任何必需检查失败都不能放行，浏览器已通过也一样。

可见 CPU 数至少 32 且内存上限至少 64 GiB 的测试机默认启用[后端分组](backend-verification.md#预检并行模式)，其他机器沿用后端常规模式。浏览器默认同时跑 4 片，为数据库初始化和前端测试保留资源。可在测试账号环境文件中设置 `BI_PRE_PR_BROWSER_WORKERS` 为 1 到 8，改变并发上限不会减少场景。共享主机不要仅按 CPU 数开满并发。

报告中的 `ms` 为测试机拿到锁后的编排耗时，不含客户端传输、排队等待与 Git 远端核验。各步骤 `startMs` 和 `packagedMs` 均从编排开始计时。后端子阶段 `backendPhases` 从验证脚本启动计时。并行耗时按结束最晚的任务计算，不能直接累加。变更并发时需在同机比较旧版与新版的完整预检，逐项核实用例、跳过、JaCoCo 行数、静态检查和实际浏览器场景。

## 回归

`node --test scripts/pre-pr.test.mjs` 在 Linux 使用本地裸仓真实推送，测试机和 GitHub 使用替身，覆盖错误拦截、重跑、工作树污染和版本过期。Windows 运行其余单元测试。用 `bash scripts/prepare-maven.test.sh` 检查临时下载失败和不可重试错误。真实验收在隔离测试机执行 full，对比分片清单、Docker 测试与后端报告，并用后端、前端和 E2E 三类改动各跑一次快速预检，确认能拦住编译错误、静态分析问题和密钥。
