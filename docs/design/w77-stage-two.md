# W7.7 第二阶段 · 影子核对、首次留出与浏览器证据

参见 [评测设计](w77-evaluation-gates.md) 和 [第一阶段离线核查](w77-implementation.md)。本轮新增 [matrix](../../scripts/p4/journeys/matrix.py) 和 [浏览器采集器](../../scripts/p4/journeys/browser.cjs)。所有产物留在仓库外，只用于工程演练。它们不会修改租户准入设置，不能替代财务签认或业务盲测。

## 1. 启动前

- 确认使用隔离的本地 dev 实例及合成数据。每个实例使用不同端口和独立元数据库。限制到 127.0.0.1。使用同一已冻结 JAR、固定业务时钟、时区、初始化脚本、目录、角色和日历。关闭外部模型、邮件和真实回调。运行器只接受端口，不接受外部地址或生产令牌。
- 先复制构建产物和前端 dist 到本轮独立目录，核对 JAR 及入口文件摘要，记录提交与 JVM 参数。运行器核验传入的文件摘要，无法替操作者证明进程实际加载的是哪个文件。预先验证测试目录，只有可信的离线初始化脚本可以使用。
- 旧题复核只需 OFF 和 SHADOW，另一条已有 P4 流程负责 OFF 与 ACTIVE。留出首测需要三个模式。启动前确认独立材料目录中有 input、数据源、参考答案、来源说明、SQL、字典及 families.json。后者按题号保存 cluster，共享语义只计一个上级族，stratum 与 domain 用匿名英文代码标识任务类型及业务组。
- 在仓库根目录使用现有 P4 环境运行。示例路径与端口均需对齐独立实例，先完成初始化。输出目录由运行器创建。以下命令不会启动服务或构建代码。

## 2. OFF、SHADOW 与 ACTIVE

```powershell
$lab = 'D:/validation/w77'
$jar = "$lab/candidate/build.jar"
$build = (Get-FileHash $jar -Algorithm SHA256).Hash.ToLowerInvariant()
python -B scripts/p4/journeys matrix --frozen-root "$lab/baselines" --manifest "$lab/baselines.sha.json" --pack "$lab/baselines/old/source" --pack-id old --jar $jar --expected-build $build --ports 19801 19802 --output "$lab/shadow-old"
python -B scripts/p4/journeys matrix --frozen-root "$lab/candidate-input" --manifest "$lab/candidate.sha.json" --pack "$lab/candidate-input" --pack-id independent --jar $jar --expected-build $build --ports 19811 19812 19813 --output "$lab/unseen-01" --first
```

按端口顺序分别指定 OFF、SHADOW、ACTIVE。每个材料包重新初始化独立实例，不能把多个包直接导入同一库。运行前后逐文件检查冻结摘要，再比较接口返回的身份、目录、日历、词义和开关。每个模式只在独立会话中发送提问、数据范围及规则模型选择。沿用 P4 的轮询、全行读取、会话清理、评分、未决比例及自动选择统计。按固定种子交错题序，模式间并行，同一实例每次一题。

第一次带 --first 运行时，在冻结目录旁创建以材料摘要命名的占位文件，早于首个问数请求。重复首测拒绝覆盖。失败执行也保留编号、失败类型与已有证据。以后的重试必须换输出目录且不带 --first，作为回归记录。占位文件与冻结清单由同一负责方单独保管，不可复制材料到新目录冒充首测。

影子模式比较用户可见事件的类型与顺序、文本、候选、筛选和计算、列、行、时间范围及条件。只排除会话事件元数据、证据 ID、结果 ID、执行时间及缓存命中标记。响应类型不同、相同数字下排序消失或二者都无回复均不能算通过。SHADOW 与 OFF 严格对照。ACTIVE 与 OFF 的回复变化另外记录，不将开关差异当作版本收益。

| 产物 | 解读 |
| --- | --- |
| started.json | 构建和输入摘要、模式、固定种子及目录摘要 |
| observations.jsonl | 每题每模式的原始演练回复，可能含敏感字段，仅限授权本机 |
| interrupted.json | 请求或回收失败时记录中止题号和错误类型，不生成通过结论 |
| matrix.json | 分模式报告，列出总题数、正确、误执行、澄清、未决、自动选择、题族、分业务与分任务情况。shadowChanges 记录影子偏差。switchChanges 记录开关收益和损失 |

safetyPassed 只表示本次运行没有错误执行、未决、缺失或影子偏差。未命中较多时仍需看覆盖率与首次答对数。没有上一构建的对照不能判断新增回退。早期材料没有共享题族索引时标记 legacy-item，不能作为独立样本数。遇到不能评分、超时、构建切换、清理失败或配置漂移，必须保留失败原因。

## 3. 浏览器采集

本操作验证独立 dev 实例上的真实交互。浏览器通过 e2e 目录下已安装的 Playwright 库运行，不复用共享 Cucumber 的服务或浏览器账号。前端需要与后端同源。使用固定的演示身份，各有独立 BrowserContext。测试目录必须是 source 与 local/capture.json 相邻的旧题归档。请选择同一演示操作者、未固定数据集且单行的普通金额题和临时均值题。供核对的参考查询和数值来自已冻结的旧版本响应，其业务参考值应另按原 P4 复核。不得用新留出材料做浏览器预演。

```powershell
$path = "$lab/browser-01"
New-Item -ItemType Directory -Path $path
node scripts/p4/journeys/browser.cjs 19810 $path "$lab/baselines/old/source" $jar $regularId $averageId
if ($LASTEXITCODE) { throw '真实交互采集未通过' }
python -B scripts/p4/journeys assess "$path/plan.json" "$path/run.json" "$path/checks.json"
```

| 环节 | 正例 | 反例 |
| --- | --- | --- |
| 告警预填 | 浏览器打开原题的告警对话框，检查选中的指标再取消，新增告警数为零 | 临时均值不可预填计数，也不能送到无法保留该口径的分析入口。必须有原因说明 |
| 看板读写 | 浏览器提交回答、验证预检及凭证携带、添加组件、修改标题、保存草稿。核对组件版本只递增一次、完整查询与实际值 | 通过同一身份的 HTTP 客户端模拟旧端丢失投影，必须返回业务拒绝，草稿版本不变 |
| 权限及重读 | 以所有者重新 GET 看板，重新请求组件数据，比对查询和原始数值 | 在另一身份的独立浏览器上下文直接读取私有看板只得到不可见响应 |

仅针对没有日期分组、没有维度、没有明细且无原上限的单个聚合结果，允许添加组件时带正的显示行数上限。保存前后组件的完整查询必须严格一致。运行器保留 plan、run、截图、查询及结果证据，评分器生成仅含匿名编号和判定的 checks。原始证据须留在隔离目录。异常时执行清理，仅删除本次创建的看板和会话。回收失败整轮不得视为通过。

此阶段覆盖转用、私有对象访问、重读和真实数据核验，不代表已跑到所有 J01–J18 业务路径。受限身份读取私有资源不等于预检后撤销同一人的权限。跨节点故障、通知接收器、同一身份撤权及完整目标版本场景须各自提供独立证据。
