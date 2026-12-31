# PR 前自动检查

[交付流程](codex-delivery.md)在授权推送、建 PR 时使用这个入口。每次推送分支都核对候选提交，创建 PR 前再核对 GitHub 上的分支。CI 和独立的审查状态继续保留。

## 一次配置

在受信任的项目工作树根目录执行。把 `bi-test` 换成已授权、支持免交互 SSH 的隔离 Linux 测试机别名。只交付本人审阅过的分支，不在有生产权限或存放业务凭据的机器上运行外部贡献代码。工具会将 HEAD 可达的完整 Git 历史传到测试机，测试机无需 GitHub 令牌。

```bash
node scripts/pre-pr.mjs --install bi-test
```

安装仅设置当前工作树的 `core.hooksPath=.githooks` 和 `bi.preprHost`。普通单工作树仓库使用仓库本地配置。共享工作树应已启用 extensions.worktreeConfig。已有其他钩子时保留原配置，手动串联 pre-push 并为两个入口各传一份原始标准输入。新克隆和独立工作树首次交付都要安装，安装时不要覆盖既有的钩子。

测试机的临时目录必须可执行脚本。测试机需 Git、Node 24、npm、Python 3、JDK 21、Bash、unzip 或 tar、Docker、Chromium 系统依赖、yamllint 1.35.1、codespell 2.4.1、Gitleaks 8.28 和 actionlint。可在测试账号的 `~/.config/bi-pre-pr/env` 设置 PATH、JAVA_HOME、Maven 和 Playwright 缓存路径。不要写入令牌。每次使用新的临时目录和独立回环端口，不复用旧服务、JAR、dist 或浏览器报告。

## 使用

```bash
# 开发时快速发现文本、基线违规和交付脚本错误，不构建也不签发通过记录
node scripts/pre-pr.mjs --quick

# 提交候选、同步最新 main 后检查整个分支，省略参数也使用自动模式
node scripts/pre-pr.mjs --auto

# 主动执行所有检查
node scripts/pre-pr.mjs --full

# 获准推送和建 PR 后执行，正文保存在仓库外
git push -u origin HEAD
node scripts/pre-pr.mjs --create "变更标题" ../pr-body.md
```

- 预检获取 origin/main，要求当前 HEAD 已包含最新主线，暂存区、工作区和未跟踪文件均干净。遇到冲突先处理，不自动改写提交。删除和标签推送不触发分支预检，混合推送中出现非 HEAD 分支则停止。
- 显式 auto 和 full 总是重新运行。钩子和建 PR 命令只复用同一测试机、同一候选和同一基线的最新成功报告。版本变化、缺报告或上次失败时自动执行。推送失败应先查原始失败任务，修复后重新检查。
- 仅在 GitHub 账号为 staff-os、远端功能分支与 main 分别匹配时，建 PR 命令才会复用同源开放 PR 或创建到 staff-os/agentic-bi 的 main。新 PR 正文自动追加候选与基线。已有 PR 不会被覆盖。正文需自行列出专项、跳过和风险。
- 本地钩子无法接管网页创建、直接调用 gh 或 API、未安装的克隆以及显式绕过钩子的操作。Codex 交付必须走上述入口，GitHub 的必需检查继续独立把关。不要把本地报告视为服务端授权。
- 报告位于 `git rev-parse --absolute-git-dir` 下的 pre-pr 目录。按时间和 SHA 留存，latest.json 指向最近一次正式检查的内容。控制台有具体命令的输出，机器报告保存步骤、耗时、计划、跳过项、后端类和浏览器场景。执行环境、SSH 或构建失败均不放行。

## 检查范围

| 累计改动 | 自动执行 |
| --- | --- |
| 所有正式预检 | 文本、与主线相比的新增违规、交付脚本、YAML、拼写、Actions、提交区间密钥扫描 |
| backend、config、docs/api | [完整后端验证](backend-verification.md)、SpotBugs、覆盖率、真实 Docker 测试、SQL 与 OpenAPI 快照 |
| frontend | 锁文件安装、npm run check、生产构建 |
| 后端、前端、E2E 或部署相关改动 | 重新构建两端，校验类型、场景绑定与服务启动，执行默认浏览器套件的八个分片，对比默认清单与实际执行场景 |
| 后端、config、docs/api、技能、E2E、无人值守执行器 | [固定评测](bi-agent-eval.md)、旧题保留与逐题比较、执行器单测 |
| 工作流、预检入口、Maven 预取、E2E 公共编排或 full | 上述全部 |

浏览器以 Gherkin 源文件和行号对照默认清单与实际分片。按每份报告的 astNodeIds 查找普通场景或场景大纲的示例行，缺少对应节点时可用报告直接给出的行号。无法定位、重复或遗漏都阻止放行。

浏览器默认不启用真实模型与无障碍专项。按 AGENTS.md 另补角色、数据库、语言、历史评测和专项验收。诊断题回放不能替代真实会话。检查工具不自动刷新契约、不修改代码、不申请审查、不合并和部署。

## 回归

`node --test scripts/pre-pr.test.mjs` 在 Linux 使用本地裸仓真实推送，测试机和 GitHub 使用替身，覆盖错误拦截、重跑、工作树污染和版本过期。Windows 运行其余单元测试。用 `bash scripts/prepare-maven.test.sh` 检查临时下载失败和不可重试错误。真实验收在隔离测试机执行 full，对比分片清单、Docker 测试与后端报告。
