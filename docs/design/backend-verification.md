# 后端并行检查

在仓库根目录运行，使用 Node.js、JDK 21 和仓库自带的 Maven Wrapper。

| 命令 | 用途 |
| --- | --- |
| `node backend/verify.mjs` | 本地完整检查，复用已有编译产物 |
| `node backend/verify.mjs --clean` | 清理各模块的构建产物，再完整检查 |
| `node backend/verify.mjs --clean --ci` | 同时启用 Maven 的 `ci` 配置，需要 Docker |
| `node backend/verify.mjs --clean --ci --pre-pr` | 资源充足的独立预检副本，分组测试并追加本轮覆盖率 |

同一工作区的构建共用 `target`，运行时请勿同时启动其他 Maven 构建。内存紧张时可以在 `backend/` 使用 `./mvnw -B -ntp -T1 verify -Dbi.eval.workers=1`。Windows 将 `./mvnw` 换成 `.\mvnw.cmd`。

## 执行顺序

1. Maven 执行 `package install:install -DskipTests`，完成 Enforcer、主代码编译、Spotless、测试编译、JAR 和 Spring Boot 重打包。测试统一在下一步执行。临时仓库位于 `backend/.verify-*`，优先使用本轮模块包，读取已有 Maven 缓存，结束后清理临时仓库。
2. 构建成功后同时启动以下三路。它们读取同一份编译产物，分别写入各自的报告。每个模块的测试只运行一次。
3. 等待全部进程结束，任一路失败都会返回非零退出码。随后逐模块检查本轮 Surefire、JaCoCo、Checkstyle 和 SpotBugs 报告。打包完成时还不能判定检查通过。

| 任务 | 范围 | Maven 目标 |
| --- | --- | --- |
| 应用测试 | `-pl bi-app` | `jacoco:prepare-agent@prepare-agent surefire:test@default-test jacoco:report@report jacoco:check@check` |
| 模块测试 | `-pl !bi-app` | 同上，各模块独立生成覆盖率报告并执行阈值检查 |
| 静态检查 | 整个反应堆 | `checkstyle:check@checkstyle spotbugs:check@spotbugs` |

默认模式下 JaCoCo 本轮数据覆盖旧的执行文件。测试分组、覆盖率门槛、检查规则和排除项由 POM 定义。每路日志带任务名称和耗时。总耗时主要取决于构建时间和最慢的一路。

## 预检并行模式

仅 `--clean --ci --pre-pr` 使用多进程分组。先执行相同的打包和安装，成功后通知预检编排器可以只读使用 JAR。随后整仓静态检查、应用测试、业务模块测试和其余模块测试并行。业务组包含 bi-agent 和 bi-domain，其他新增模块由基础组兜底。业务测试可使用本轮已经安装的依赖，不必等引擎的数据库测试结束。

应用组最多使用 3 个 Surefire 进程，基础组每个模块最多 2 个，业务组沿用单进程。每个模块仍只运行一次 Surefire，保留默认发现、Docker 分组和全部测试。多进程组在 clean 后向同一模块的 JaCoCo 执行文件追加探针结果。所有进程结束后，仍按模块执行原 report 和 check 并核对本轮报告。禁止复用上轮执行文件或降低覆盖率阈值。

RealDatabaseTest、DirectSourcesTest、PostgresIntegrationTest 和 PostgresLearningTest 的数据库容器用 `withTmpFs` 把数据目录放在内存，避免多个数据库同时初始化时争抢机械盘。容器仍按测试类新建并销毁，不跨测试类、分支或预检复用，防止写死的库名、账号和各分支的迁移脚本互相影响。SQL Server 镜像以 `mssql` 用户（10001）运行，挂载时需指定属主。本机与 CI 使用同一设置。

DirectSourcesTest 为独立的 SQL Server 测试容器设置 `MSSQL_MEMORY_LIMIT_MB=4096`，避免在大内存宿主机上按数百 GiB 初始化缓冲池。测试仍使用原镜像、真实 JDBC 连接和原启动超时，按次新建并销毁。该设置不影响部署和外部数据源。

## GitHub Actions

构建 JAR、验证模块、应用测试与覆盖率汇总共用 [Maven 准备步骤](../../.github/actions/setup-maven/action.yml)。Wrapper 安装目录按系统、架构、启动脚本与发行包配置摘要缓存。首次下载时由 Wrapper 核对固定的 SHA-256。缺少 unzip 的精简镜像沿用 tar.gz 下载，使用独立的 distributionTarSha256Sum。升级版本时从 Maven Central 获取 ZIP 与 tar.gz，分别与 Apache 官方发行包的 SHA-512 核对后更新地址和两份摘要。更新 mvnw 时保留 tar.gz 校验逻辑。

[预取脚本](../../scripts/prepare-maven.sh)只运行 `./mvnw --version`。仅当 Wrapper 报下载失败且存在临时网络错误或 HTTP 408、429、500、502、503、504 时，保留每次输出，分别等待 2 秒和 4 秒，最多再试两次。摘要错误、普通 404、依赖解析和测试失败均不重试。根目录运行 `bash scripts/prepare-maven.test.sh` 可离线验证分支和退出码。

依赖缓存按下面的规则工作：

- 下载的包放在 `~/.m2/repository/cached`，本次构建安装的上游包放在 `installed`，只缓存前者，避免跨提交复用 SNAPSHOT。由 `MAVEN_ARGS` 里的 `aether.enhancedLocalRepository.split` 开启。不能改用 `maven.repo.local.head`，它会把下载的包写进临时仓库，缓存存不到任何新内容。
- 每个任务组用自己的 `scope`。各组用到的插件不同，共用一个键时，先结束的任务会存下不完整的内容，而缓存存下后不能修改。新增 Maven 任务时使用新的 `scope`，夜间任务只读取 `app-tests`。
- 键由各模块 POM、`ci.yml` 和准备步骤的摘要组成，工作流换了 Maven 目标就会重新保存。没有完全匹配时先恢复同组最近一份，只下载差异。
- 只有主线推送写缓存，PR 只读取。旧版本依赖会随恢复逐渐累积，体积明显变大时提高键里的 `v1`。

下载依赖遇到 HTTP 429、500、502、503、504 时最多重试 6 次，从 5 秒起逐次多等 5 秒，共约 105 秒。服务器给出 `Retry-After` 时按它等待，超过 5 分钟则直接失败。设置在 [maven.config](../../backend/.mvn/maven.config)，本地、预检、镜像构建和 CI 共用。404 不重试。

修改后端或配置时，按模块组并行验证。修改 CI 工作流本身时同时触发前后端检查。各组都核对 SQL 和 OpenAPI 快照，报告按组保存到 `backend-reports-组名`。

| 组 | 完整验证范围 | 每个模块的 Surefire 进程上限 |
| --- | --- | --- |
| foundation | 父 POM、bi-core、bi-engine、bi-review 及未单列的新模块 | 2 |
| business | bi-agent、bi-domain | 1 |
| app | bi-app | 每片 1 个进程，5 片独立运行 |

后两组先把当前提交的上游依赖安装到运行器的临时 Maven 仓库，依赖的测试和质量检查由其所属组负责。运行器从空的构建目录开始，JaCoCo 追加同模块不同测试进程的数据，按原 POM 门槛检查。复跑分组命令前须清理旧的覆盖率数据。增加模块或修改依赖时要复核分组与上游安装范围。

应用组的 `app-static` 独立执行 `verify -Pci -DskipTests`，完成格式、静态分析和打包。测试分片同时在 `-Pci` 下先执行 `test-compile`，再用 POM 的 `jacoco:prepare-agent@prepare-agent surefire:test@default-test` 运行分片。按编译后的包名和类名分配测试，问数评测单独一片，应用主包按首字母分三片，其他类归最后一片。每片的 Surefire 报告和执行数据保存在 `app-tests-片名`。全部通过后，汇总任务逐片核对并追加本轮的 JaCoCo 数据，根据同一提交编译的类执行 `jacoco:report@report jacoco:check@check`，沿用应用模块的覆盖率门槛。

浏览器回归只等待本轮的 `web-dist` 和 `e2e-server`。Cucumber 按场景分片，每片独占服务、数据库与浏览器，沿用默认标签和零场景失败检查。可在 `e2e/` 运行 `node scripts/run-cucumber.ts -- --shard 1/8` 复现第一片，报告名为 `cucumber-report-1`。静态检查、全部场景的试运行和服务启动测试独立执行一次。

用同一版本的完整报告作对照。按模块比较 Surefire 用例、跳过项、JaCoCo 行计数和静态分析结果，确认 RealDatabaseTest、DirectSourcesTest、PostgresIntegrationTest、PostgresLearningTest 实际运行。按文件与场景位置合并各片的 `report.ndjson`，核对无遗漏、无重复。记录从工作流创建到 `result` 完成的时间，包含排队与上传下载。并发占用增加，运行器不足时排队会延长总耗时。

`result` 在各任务成功后再运行 `node scripts/ci-evidence.mjs 报告目录 --backend`，核对本轮上传的报告，避免测试被跳过或遗漏时仍显示通过：

- 九个必验测试类都有报告，实际执行且没有超出约定的跳过。名单与预检共用 `scripts/pre-pr-run.mjs` 的 `requireTests`。未改动后端时不核对。
- 八个分片的场景合起来与 `expected-scenarios` 完全一致。这份清单由 `e2e-check` 按默认标签试运行生成。

## 维护与核对

标准 CI 继续执行 `./mvnw -B -ntp verify -Pci`，并检查 SQL 与 OpenAPI 快照。并行脚本显式调用打包之后的检查目标，新增 Maven 门禁时应同步更新脚本。修改流程后，在相同配置下分别运行标准 `clean verify` 和并行 `--clean`，核对各模块 Surefire 用例与跳过项、JaCoCo 覆盖行、静态分析结果，以及[问数评测](question-evaluation.md)的逐题结果。两次构建会写入相同的报告目录，比较前先保存首轮结果。
