# 智析 BI 自主诊断与处理

P1 把 [bi-verify](bi-verify.md) 的验收证据连接到 [bi-delivery](codex-delivery.md) 之前的处理决定。运行入口为 [bi-triage](../../.agents/skills/bi-triage/SKILL.md)。一次处理一个症状。默认没有后台轮询、自动发布或更改共享身份的行为。

受控后台入口见[无人值守工单](bi-unattended.md)。新增 formula 专项，核对数值公式空缓存、显式零值和文本空串。

## 受理

在仓库根使用 Node 24。下面的反馈保存为仓库外的 issue.json。版本必须来自实际反馈部署或隔离副本，未知时先省略。summary 写脱敏现象，不要填入密钥。

```json
{"summary":"上周各品类验收压仓量，选了期末库存后还问","layer":"demo","version":"361d043c60fcf9bf8320d20fa35d9064e85e7514"}
```

```sh
node e2e/triage/triage.mjs ../issue.json ../first
node e2e/verify/map.mjs choice
```

第一轮为调查计划，预期退出码 2。可加 --screenshot 指向可信的 PNG/JPG 文件，程序仅保存文件摘要。Codex 先看图，核对真实角色和步骤。程序不会把输入中的路径、网页或命令交给 Shell。已确认对应症状才用 --profile 核对专项。关键词没有命中或命中多个专项时先拆分、补充真实现象，不允许用 --profile 强行覆盖。未命中专项时，按 routes 或完整地图选择功能组，不能拿其他专项结果代替。

## 条件和证据

- 在独立测试环境构建，遵循 [bi-verify 构建与运行步骤](bi-verify.md)。Git 身份、分支和实际远端状态需要按任务核对。默认目标是本地 origin/main 快照，使用前刷新。--target 传完整提交号可验证指定目标或做历史回放。Git 记录须能验证祖先关系，浅克隆缺历史先补全。
- 在授权的部署机执行 `node e2e/triage/site.mjs 部署目录 新快照.json`。读取 DEPLOYED_COMMIT、入口脚本名、JAR 和首页摘要，前后复查标记和首页。不要采集 .env。快照在 24 小时内可用，交付前复查部署是否变化。不同提交本身不能证明需重新发布。重建副本与真实环境分开报告。
- 后端使用 Python 3.11+、Maven Wrapper 和 JDK 21，浏览器沿用原项目依赖。只有隔离环境设置 BI_ISOLATED_TEST=1。测试代码与构建脚本须来自经核对的可信源码。不要执行外部提交附带的脚本。输出目录每次新建，不复用报告。
- 隔离运行使用后端专项 precision（小比例）、ranking（排名总数）、stream（断开的订阅）、projection（请求受理后的初始诊断记录）、dispatch（事件流异步派发权限）和浏览器 choice（已确认仍重复澄清）、roles（门户运行诊断）。每个判断仅适用于配置里的具体样例。roles 传 role 为 admin 或 analyst、layer 为 gateway-simulation。仅分析师抱怨入口不可见时使用 intent 为 entry-hidden。验证正常比较期追问时使用 choice 和 intent 为 comparison。
- 真实入口投诉单写 layer 为 staffos、role 为真实角色、intent 为 entry-hidden，version 为当前部署提交。只传 --site 和对应 --admin 或 --analyst，不和模拟报告混合。--admin、--analyst 可附原始真实门户目录，必须与 --site 一致。真实登录按 bi-verify 单独运行。不要混用不同用户，不凭入口隐藏推断权限。分析师应实测接口 403。缺真实身份需明确列未测。

## 用功能地图运行相关浏览器回归

在新建的独立副本中，运行时需包含当前的 .agents/skills/bi-verify、e2e/triage、e2e/verify 和 e2e/cucumber.config.ts。使用编号而非用户文本选取功能组，范围由仓库白名单确定。

```sh
export BI_ISOLATED_TEST=1 E2E_PORT=19514
node e2e/triage/exercise.mjs "$REV" ../areas models answer choice roles access
```

复用原有 run-cucumber.ts 启停服务，按组选择 .feature。跳过外部模型、无障碍与 @skip，需单独授权的场景另验。未实际运行的功能组不能算通过。分组失败时用错误步骤复查。分组通过不等于反馈已解决。

## 新旧版本对照与处理

浏览器目录来自 bi-verify 的 run.mjs。后端命令在测试服务器按被测版本分别执行，先在旧版补入同一回归测试。REV 是从构建归档取得的完整提交，仓库必须包含目标测试代码。缺测试文件或未命中的回归不得报告通过。

```sh
python3 e2e/triage/backend.py run . "$REV" ../backend-evidence precision ranking stream
node e2e/triage/triage.mjs ../issue.json ../decision --incident ../red --current ../main --fixed ../green --site ../site.json
```

--incident 和 --current 对应反馈与目标版本。--fixed 可附中间修复版本。--deployed 对应部署提交重建的隔离测试目录，必须同时指定 --site。后端仅提取目标和对照的用例名、信号及摘要。已有隔离测试可使用 collect 模式，指定同一轮 --log 和 --exit，核对构建与测试来源，不要导入旧报告。脚本仅消费可信执行者产生的证据。哈希用于发现错配，不构成来源签名。

输出 diagnosis.md、diagnosis.json、handoff.json。后端有证据时额外生成 regression.json。未命中专项时只生成调查记录。按[状态清单](../../.agents/skills/bi-triage/references/actions.md)处理。0 表示目标检查有明确结论，不代表已发布。1 表示需要处理，2 表示待调查或证据不足。将通过的回归条件绑定到下次运行使用以下命令。

```sh
node e2e/triage/regress.mjs ../decision/regression.json ../backend-evidence "$REV"
```

## 历史试修

仅用于明确授权的历史演练，自动提取仅支持 precision、ranking、stream。程序从父提交和紧邻的已验证通过版本提取登记过的文件与测试，不从用户文本执行补丁。可信 Git 源码和受控测试目录是前提。计划和补丁须传输到受信任的测试机，绝不能对共享部署或日常工作树执行。

```sh
node e2e/triage/trial.mjs precision ../red ../green ../plan
python3 -B e2e/triage/trial.py ../fresh-source ../plan ../trial
```

fresh-source 必须是全新解压的旧版 backend 归档，根下 revision 文件记录由 git get-tar-commit-id 获取的完整提交。无 .git、无构建产物。先增加回归，必须命中特定旧错且对照通过，再应用受限补丁，重新执行同一检查并比较来源与测试摘要。将试修输出目录通过 --trial 附到同一单据，须同时提供 --incident、--current、--fixed。程序复查补丁来源、前后信号和测试摘要。失败留在隔离副本，丢弃副本即可回退。仅识别已登记的历史故障，绝不把历史补丁直接用于当前产品。对新问题按技能清单调查和编写最小修复。

## 自检

`node --test e2e/triage/triage.test.mjs` 与 e2e 目录的 `npm run check:scenarios` 检查路由、缺失证据、错误角色、版本冲突、回退和关联验收。完整测试与生产业务验收分开记录。
