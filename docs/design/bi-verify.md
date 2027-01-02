# 智析 BI 自主验收

用 [$bi-verify](../../.agents/skills/bi-verify/SKILL.md) 从用户描述定位入口，再用固定证据验收。默认只做验证。修复按本次任务范围执行，发布另按 [交付流程](codex-delivery.md)。

## 从反馈定位场景

在仓库根目录运行 Node 24。无参数列出全部分组，传编号精确查看，用关键字查相关分组。输出包含演示身份、前置入口、预期、反例、实际文件、场景与标签。一个文件可能跨多个角色，执行前核对对应 Scenario。未知反馈返回 2。

```sh
node e2e/verify/map.mjs "已经选择了怎么又问"
node e2e/verify/map.mjs roles
node --test e2e/verify/verify.test.mjs
```

[功能地图](../../.agents/skills/bi-verify/references/map.md)负责导航。完整场景以 e2e/features 为准。新增、改名或删除文件须同步地图，改业务路径要同时复核角色、预期、反例和实际选择器。检查会拒绝孤立、重复、消失或没有场景的文件。单个问题先用下节的通用命令复现。需要整组回归时使用原有 Cucumber 入口，例子如下。

```sh
cd e2e
node scripts/run-cucumber.ts -- --tags '(@clarification-edit or @portal-diagnostics) and not @axe and not @external-model'
```

演示场景仅在独立测试副本执行。角色、模拟网关、数据、浏览器上下文与共享站点隔离。并发使用不同源码目录和端口，避免覆盖 cucumber-report。按需单独启用无障碍及外部模型场景。外部调用和共享站点写操作需在授权范围内。

## 通用验收命令

[drive.ts](../../e2e/verify/drive.ts) 启动一个独立的演示环境，服务和浏览器在命令之间保持运行，可以逐步操作和观察。先构建好后端 jar 和前端 dist，并在 e2e 执行过 `npm ci` 和 `npm run e2e:install`。

| 命令 | 作用 |
| --- | --- |
| `doctor [--root 目录] [--port 端口]` | 只读检查 JDK、浏览器、产物摘要、产物是否比源码旧、端口归属、未清理的运行及其登录状态 |
| `open 编号 --as 身份` | 首次执行时启动服务，登录后进入功能地图登记的页面。再次执行可切换页面或身份 |
| `ask "问题"` | 提问并等待结束，返回 `status`、澄清选项、结论、理解的条件和结果表前 20 行 |
| `choose "选项文字"` | 点最近一轮澄清的选项，返回内容同 `ask`。文字可以只写一部分，但必须恰好命中一项 |
| `snapshot [区域名]`、`shot [区域名]` | 保存可访问性树或截图，区域名如「回答」「需要澄清」 |
| `cleanup` | 停止本轮的服务和浏览器，删除含登录令牌的浏览器资料，保留截图、快照和日志 |

- 每条命令输出一个 JSON。退出码 0 表示命令完成，2 表示受阻，`next` 说明下一步。命令完成不等于功能正确，结论由验收人对照预期给出。
- `open`、`ask`、`choose`、`cleanup` 支持 `--dry-run`。
- 验收其他版本时，给首次 `open` 加 `--root` 指向已构建的副本。副本没有 Git 时须用 `--rev` 提供完整提交号，否则 `version.sha` 为空。`version.stale` 为 true 表示构建后源码又改过，须重新构建。
- 只连接自己启动的回环服务。设置了 `E2E_REUSE_SERVER` 或 `E2E_BASE_URL` 时拒绝执行。
- 证据默认写入系统临时目录的 `bi-verify`，可用 `BI_VERIFY_HOME` 指定其他位置，不要放在仓库内。`server.log` 留在隔离区，不随报告提交。
- 同一仓库目录有多个未清理的运行时，用 `--run` 指定。其他工作树的运行互不可见。`cleanup` 只停止命令行带本轮标记的进程。

## 两组真实缺陷的对照实验

使用当前仓库的验收程序，分别指向两个已构建的历史副本。使用本仓库可信的历史提交，副本只需要后端 jar 和前端 dist。测试环境准备 JDK 21、Node 24、Maven Wrapper、Chromium 和依赖，源码提交号取自 git rev-parse 或 git get-tar-commit-id。不要在本机打包后上传。

| 编号 | 修复前 | 修复后 | 必须观察到的差异 |
| --- | --- | --- | --- |
| choice，#74 | 361d043c | a469843e | 选库存后再次问原词，修复后一次得到按品类拆分的上周库存，固定演示数据为 3 行。缺比较期仍需问环比或同比 |
| roles，#82 | b6df4ccc | 36731384 | 模拟网关下管理员的概览接口一直为 200，修复后页面出现入口并可进入概览。分析师两版都不见入口且接口 403 |

在测试环境用全新目录从对应提交构建。示例在测试环境的仓库根执行，历史版可用 git archive 导出后解压到独立目录，SHA 从归档读取。不要复用其他提交的旧产物。前后端单侧完全未变时可核对源码树后复用该侧。报告中的 version 是调用方提供的构建来源，必须单独核对。jar 和 index.html 摘要用于核对本次加载的产物，不能单凭文件名断定版本。

```sh
REV=$(git rev-parse HEAD)
(cd frontend && npm ci && npm run build)
(cd backend && ./mvnw -B -ntp package -pl bi-app -am -DskipTests -Dquality.skip=true)
```

回到当前仓库，在 e2e 执行过 `npm ci` 和 `npm run e2e:install` 后运行。BEFORE 为旧版副本的目录，REV 为它的完整提交号。

```sh
export E2E_PORT=19513
node e2e/verify/run.mjs choice /tmp/choice-before "$REV" --root "$BEFORE"
```

构建示例只生成运行产物，不能代替项目门禁。对修复版副本重复同样的步骤，将证据目录换为 /tmp/choice-after。两个版本使用不同端口时可以同时运行。roles 同理。目录必须新建，父目录需已存在。先核对两个报告及截图再比较。

```sh
node e2e/verify/run.mjs compare /tmp/choice-before /tmp/choice-after
```

- 0 PASS 表示该角色与路径达到预期。1 FAIL 表示观察到目标历史缺陷，旧版预期为 1。2 BLOCKED 表示条件或证据不全或出现其他异常，核查后重跑。脚本启动或文件系统报错时没有有效报告，不得仅凭退出码认定缺陷。
- compare 要求同一专用探针、同一环境类型、不同提交、产物摘要有变化、旧版 FAIL 和新版 PASS。保留双方 PNG 与逐项 JSON，程序会复算截图摘要并与报告交叉核对，单独两份汇总报告不能通过。提交先后关系和业务等价性仍需人工或主控核对。不要把两个绿色版本当作修复证明。
- 选择题检查页面在确认前没有结果表。是否提前执行 SQL、数值是否正确需独立核对后端记录、回归和预期数据。角色探针在真实隔离服务中模拟网关，不能证明线上 IAM 配置正确。
- 运行目录包含 report.json、逐项 JSON、截图和 server.log。产品主线和历史副本分开存放。仅保留脱敏后的证据并按[模板](../../.agents/skills/bi-verify/references/report.md)报告。

## 真实 StaffOS 登录

只在已授权测试站点运行。核对部署记录、实际服务和 dist/index.html，提供 BI_DEPLOYED_SHA（完整提交）、BI_WEB_ASSET（入口文件名如 index-example.js）及 BI_PORTAL_ORIGIN（协议、主机和端口，无尾斜线）。分别用已获授权的管理员和分析师测试账号，经安全环境变量注入 BI_PORTAL_USER 和 BI_PORTAL_PASSWORD。避免明文参数、记录环境变量或向仓库写凭据。

```sh
node e2e/verify/portal.mjs admin /tmp/live-admin
# 切到获准使用的分析师测试身份后再执行
node e2e/verify/portal.mjs analyst /tmp/live-analyst
```

缺少测试分析师时，可在获授权的 IAM 测试租户创建独立短期账号，仅分配 bi:analyst，设置 15 分钟到期，不填真实联系方式。核对唯一身份、角色与到期时间。无论验收成功与否，都要用本轮创建的身份标识和名称双重核对后立即删除，复查可用账号为零。IAM 软删除保留记录及审计，验收脚本本身不会创建、提权或删除账户。

每次新启浏览器，仅支持同源 /login 表单。检查身份、挂载入口、实际加载的资源、无本地 BI 令牌、入口和概览接口。管理员还核对两块概览内容。登录或资源校验失败按 BLOCKED 处理。外部身份提供商或二次验证需要走已授权的正常交互流程并另记证据。复查部署标记，期间换版则重测。只保留入口截图和结构化字段。真实站点与模拟身份分别报告，不能相互替代。

## 复核清单

1. 对照报告的 version 与归档提交、静态入口和后端产物摘要。choice 两个相邻版本的前端源码相同，roles 两个相邻版本的后端源码相同。不可推断不同版本的真实站点也已通过。
2. 运行 `node --test e2e/verify/verify.test.mjs`，检查漏登记、零场景、异常角色、对照缺失、缺截图、相同产物和误用共享站点等负例。此检查已接入现有 `npm run check:scenarios`。专用浏览器验收须独立运行。
3. 在测试环境的 backend 目录可另运行下列专项检查。ChoiceReplayTest 的 confirmUnknownMeasureOnceWithTheWholeQuestion 会核对确认前执行 0 次、确认后执行 1 次及查询语义。若还修改了业务代码，继续执行 AGENTS.md 的通用门禁和 [docs/regression](../regression/) 对应领域的规则。

```sh
./mvnw -B -ntp test -pl bi-agent -am -Dtest=ChoiceReplayTest,MultiChoiceReplayTest,ClarificationOptionsTest,MetricChoicesTest -Dsurefire.failIfNoSpecifiedTests=false
```
