# 单表问数、明细查询与实体消歧

本文件整合单表问数（明细、计数、聚合、实体识别、模型推理与执行前核对）的当前实现架构、安全边界与评测复现方法。

## 1. 适用范围与处理链路

当用户在单数据集限定场景下发起新问句（非已验证问句，且未命中普通对话/目录分流）时，`AgentService` 在进入常规多指标规则查询前调用 `TableIntent.parse(...)`：

1. **模型推理路径（可选）**：当会话选用了非规则引擎模型（`RoutedParser.table` → `LlmQuestionParser.table`）时，优先由 `TableReasoner` 结合本地召回的实体与列候选生成紧凑的结构化意图，再经 `TableExecutionCheck` 与 `SemanticCompiler` 核对后执行；校验不通过或无模型时回退到规则路径。
2. **规则推理路径（`TableIntent` / `TableVocabulary`）**：本地解析单表的明细读取、去重/非空计数、单表聚合、筛选、排序与前 N 排名，支持仅含计数型指标（`COUNT`）的数据表。
3. **语义编译执行**：
   - 明细读取使用语义查询协议（SemQ，`semq/v1`）的 `options.rollup = "detail"`（`SemanticQuery.detailRows()`），由 `SemanticCompiler` 按原表行粒度编译，不生成 `GROUP BY` 聚合，仍完整下推租户、行级权限、列级脱敏与密级拦截。
   - 左关联且不会重复记录的维表可以一起列出，其他连接、SQL 视图和密级大于 0 的度量不展开明细。
   - 由 `TableIntent` 识别的单表明细不写入多轮追问上下文 `frame`，也不生成推荐追问。由常规规则解析识别的明细会保存条件，可以继续追问，见[陌生业务库问数](unfamiliar-business.md)。

### 关键组件（`backend/bi-agent`：`io.staffos.agent.nlq`）

- **`TableVocabulary`**：从目标数据集抽取可见字段、度量与维度词汇，支持无数值度量仅含 `COUNT` 的数据表。
- **`TableIntent`**：识别明细、计数、常规聚合、数值条件与单位换算（`万`、`亿`、`%`、`元`、`美元`、`股`、`平方米`）；列头无单位时拒绝猜测换算。
- **`EntityCandidates`**：本地匹配实体简称与常见别名（公司、股票、城市、视频平台等，最多返回 12 个候选）；存在同名歧义时拒绝静默猜测。
- **`TableReasoner`**：向模型仅传递裁剪后的列清单（最多 80 列）、实体候选与紧凑指令码（`D`/`S`/`A`/`H`/`L`/`C`/`E<n>`/`F<n>`/`X`，单次提示词上限 4,800 字符、数值约束上限 6 条），禁止模型裸写 SQL。
- **`TableEvidence` / `TableExecutionCheck`**：执行前逐项核对问题中的筛选条件、排除条件、排名上限、聚合方式与单位要求，防止模型静默丢弃条件或错用字段；核对不通过则澄清或拒答，不直接出数。

## 2. 安全与权限边界

- 所有查询仍经过 `SemanticCompiler` 与权限引擎编译执行，行级权限、隐藏字段与列级脱敏与普通语义查询完全一致。
- 无法表达的条件（如跨表子查询、复杂相关性计算、缺少目标列或单位冲突）必须走澄清，不得丢弃条件后给出近似结果。

## 3. 回归与评测复现

### 3.1 常驻单元测试（H2，无需外部依赖）

日常修改单表语义理解、明细查询、实体识别或执行前校验时，直接运行：

```bash
cd backend
./mvnw test -pl bi-app -Dtest=TabularQuestionTest
```

`TabularQuestionTest` 在隔离 H2 环境中覆盖明细、计数、聚合、实体匹配、单位校验、执行前核对与权限边界。

### 3.2 公开 TableQA 离线评测（可选）

仓库在 `scripts/p4/tableqa/` 保留公开 TableQA 离线评测与多模型对照脚本，用于在大规模真实单表数据集上评估无错误执行率与回答准确率。评测在隔离 PostgreSQL 中运行，禁止将外部数据集文件或模型密钥提交到仓库。

**核心脚本与入口**：
- 数据冻结与入库：`scripts/p4/tableqa/freeze.py`、`holdout.py`、`import_sql.py`、`snapshot.sql`、`export.sql`
- 离线评分与对照：`scripts/p4/tableqa/score.py`、`paired.py`、`replay.py`、`compare_models.py`
- 脚本单测：`python -B -m unittest discover -s scripts/p4/tableqa`
- Java 评测入口：`backend/bi-app/src/test/java/io/staffos/app/PublicTableQaTest.java`（默认仅在显式提供环境变量时运行）

**常用环境变量**：

| 环境变量 | 说明 |
| --- | --- |
| `BI_P4_INPUT` | 冻结题集目录 |
| `BI_P4_PASSWORD` | 隔离评测 PostgreSQL 密码 |
| `BI_P4_MAINTENANCE` | 设为 `true` 时运行建模维护计时场景 |
| `BI_P5_HOLDOUT` / `BI_P5BC_HOLDOUT` | 指定 P5 / P5bc 盲测题集目录（对应 `p5_blind` / `p5bc_blind`） |
| `BI_P5_REPLICA` | 复核副本目录（对应 `p5bc_replica`） |
| `BI_P5_REPLAY` | 回放记录路径 |
| `BI_P5_ENABLE` | 启用单表评测开关 |
| `BI_P5_MODEL_PORT` | 本地回环兼容 Chat Completions 模型端口 |

相关评测文档：
- 统一 307 题回归集见 [问数评测集](question-evaluation.md)
- 企业隔离盲测脚本见 [业务本体独立盲测](business-blind-validation.md)
- 模型接入与回环配置见 [大模型管理与切换](model-management.md)
