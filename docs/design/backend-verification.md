# 后端并行检查

在仓库根目录运行，使用 Node.js、JDK 21 和仓库自带的 Maven Wrapper。

| 命令 | 用途 |
| --- | --- |
| `node backend/verify.mjs` | 本地完整检查，复用已有编译产物 |
| `node backend/verify.mjs --clean` | 清理各模块的构建产物，再完整检查 |
| `node backend/verify.mjs --clean --ci` | 同时启用 Maven 的 `ci` 配置，需要 Docker |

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

JaCoCo 本轮数据覆盖旧的执行文件。测试分组、覆盖率门槛、检查规则和排除项由 POM 定义。每路日志带任务名称和耗时。总耗时主要取决于构建时间和最慢的一路。

## 维护与核对

标准 CI 继续执行 `./mvnw -B -ntp verify -Pci`，并检查 SQL 与 OpenAPI 快照。并行脚本显式调用打包之后的检查目标，新增 Maven 门禁时应同步更新脚本。修改流程后，在相同配置下分别运行标准 `clean verify` 和并行 `--clean`，核对各模块 Surefire 用例与跳过项、JaCoCo 覆盖行、静态分析结果，以及[问数评测](question-evaluation.md)的逐题结果。两次构建会写入相同的报告目录，比较前先保存首轮结果。
