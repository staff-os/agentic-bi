# P4 公开业务表独立评测

## 数据和独立性

使用[追一科技中文 TableQA](https://github.com/ZhuiyiTechnology/TableQA/tree/46aff3e65ff5db1f90a4094a3c4c411f673b3a5c)的 test 与 final 划分。原始资料包括公开报表和电子表格，题目由外部标注者编写并配有 SQL 结构，详见[论文第 3 节](https://arxiv.org/abs/2006.06434)。这是独立的中文表格问答基准，不能视作客户真实提问日志。原始材料不入库。

按固定规则选取有标题且标题或字段含业务词的表，限制为单列数值查询或计数。使用标准标注的结构信息做选样、去重和事后评分，不以任何系统预测、能否回答或结果是否非空筛题。按固定散列序选样，表编号、规范化标题、问句、数据行内容以及目标列名与聚合、连接符和条件列运算符组成的结构签名分别排重，另排除项目评测旧题。字段名不同但语义相同的说法仍可能相近。没有把外部标注转换为提示或词表。标准答案在发布者提供的 SQLite 库只读执行，并在评分时复算。

## 环境和边界

测试服务器使用独立 PostgreSQL 16 库。建模、会话、规则解析与取数由本地 Spring 测试进程执行，通过回环隧道连接服务器上的只读业务库，平台元数据隔离在 H2。每题已知表，使用管理员视角，限定为首问，未调用外部模型、向量服务或浏览器。无多轮、跨表关联、跨租户授权或真人试用结论。

静态表没有统一业务日期。为满足 BI 时间字段约束，在 PostgreSQL 表上追加固定技术列 snapshot_day，取 2026-12-14，仅用于承载快照。若回答把技术日期当成业务趋势，按错误执行处理。

P2 先读取物理元数据和中文字段注释，独立记录建议。问数另用通用适配器为各数值列生成求和、均值、最大、最小、计数等可执行口径，文本列提供维度及计数。适配器不是 P2 自动生成的指标。生成口径不等于业务认可，尤其不能默认跨实体累加百分比、价格或每股数据。使用 SpecCompiler 编译候选快照，通过 AgentService、正式规则解析器、QueryService 和真实 PostgreSQL 数据取数。三组逐题交替执行，输入问句保持原样。

1. 原始字段组保留原表头和基础口径，不补维值。
2. 语义增强组补充维值、字段去单位名称和通用业务别名。
3. 联合组在第二组基础上启用 ACTIVE，按元或百分比的列生成受口径约束的建议。其余单位不强行套用。这里测的是候选对首轮回答的增量，没有模拟用户点选。

## 复跑

1. 在仓库外新建目录，按上述提交下载 `test/test.json`、`test/test.tables.json`、`test/test.db`、`test/standard.json` 和 `final/final_test.json`、`final/final_test.tables.json`、`final/final_test.db`、`final/standard.json`。将路径的斜线替换成短横线作为文件名。Python 依赖见[验收流程](business-blind-validation.md)。
2. 执行 `python -B scripts/p4/tableqa/freeze.py $root` 和 `python -B scripts/p4/tableqa/import_sql.py $root`。另存 freeze.json，评测进程的输入目录只放 questions.jsonl。原始题目、标注、预测和连接凭据均放在仓库外。
3. 只向新建的空数据库 p4_tableqa 装载 load.sql。创建只读用户 p4_reader，授予连接和 schema 使用权限，不授予写权限。执行 [snapshot.sql](../../scripts/p4/tableqa/snapshot.sql)，用 psql 的无标题、非对齐安静输出将 [export.sql](../../scripts/p4/tableqa/export.sql) 结果保存为 copied.jsonl。对账时按原表列序核对每行，排除技术列。数据库只映射到回环端口 18497。
4. 在 backend 下设置 BI_P4_INPUT 为独立运行目录，BI_P4_PASSWORD 通过运行环境提供。运行 `./mvnw -pl bi-app -am test -Dtest=PublicTableQaTest#runFrozen -Dsurefire.failIfNoSpecifiedTests=false`。在项目根目录运行 `python -B scripts/p4/tableqa/score.py $root $env:BI_P4_INPUT`。核对 review 条目并保留审计明细。再次验证须使用新的运行目录。
5. 独立运行同一测试类的 maintenance 方法，另设 BI_P4_MAINTENANCE=true。使用固定编号 p0085 的影院表演练两位不同测试身份的治理操作，不读取盲测文本。回放的是单独设计的正反例，未通过的提案不发布。服务处理时间仅计保存、回放与复核，不含人工分析、录入、协作和排队。

## 计分

正确需满足目标列、条件及完整数值集合一致，重复值保留。单条明细允许在过滤后唯一的行上使用 SUM，多实体则要求分组且每组唯一。计数等聚合按标准标注严格区分。不能自动裁定的等价变换单列复核。错误执行率分母为所有题，错误空结果也计入；另列实际显示错误数字的题数。所有题都有参考查询，澄清、对话和报错均不计正确。

本次 302 题，三组各自完整运行两遍，复跑只验证可重复性。逐题评分一致。首轮直答正确数分别是 0、18、18，错误执行数分别是 9、22、22。仅在 18 张表上生成 46 个 P2 指标建议，独立对账全部算术一致；与 24 道求和题目标表及列相符的建议只有 3 个。分组字段和数据值本身有帮助，但不能据此认为自动生成的业务口径已可靠。不能把本轮得分与只考察推荐、点选和反例的小题组直接比较。
