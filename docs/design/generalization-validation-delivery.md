# P0-6 · 原始数据建模与连续问数的隔离验证

[阶段设计](generalization-validation.md) · [原有单轮采集](w77-stage-two.md) · [实现](../../scripts/p4/journeys/study.py)

新增的 `journeys register`、`panel`、`study` 用于在不同构建、建模方式和选表模式下验证同一批练习材料。可依次启动本地隔离实例。成绩不得写入自动化准入。每轮只向问数 API 提交提问文本、可选数据集、规则模型选择和是否开始新一轮任务。

带排名上限的任务必须在冻结时记录上限及排序依据。若核对时缺少这些材料且实际有截断，保留待复核，即使首行与参考数字恰好一致。可以在独立补充记录中比较完整结果、排名边界和并列情况，不能覆盖首次判定。

自动选表准入仍需管理员独立确认。并发提交时，模式和修订可能在不同时间读到，当前模式已等于目标值时会重新核对修订。其他人已先提交的请求返回版本冲突，未改变原有准入条件。

## 1. 准备与隔离

1. 独立保管者在仓库外准备目录。放入原始数据字典、版本化源文件、独立 SQL、参考结果、材料来源说明、原有 P4 的 `input`（含 manifest.json）、`families.json` 和 `sessions.json`。保存首次成绩与后续复测，开发预演另用不同材料。题号、模板族和标注不得参与产品处理。
2. 单轮沿用 [P4 材料规范](business-blind-validation.md)。每个单轮题的 `families.json` 条目用 `cluster` 保存真实上级模板族，用 `domain` 和 `stratum` 标明来源及任务。只换业务名、字段名或数据值的表达属于同一族。
3. 多轮为 JSON 数组，各项包含 `id`、`actor`、`datasets` 和 `turns`。每步有 `text` 和独立的 P4 `gold`，只在本地评分时读标注。第一步开启新会话，其后始终使用同一会话，等待当前轮结束事件后才提交下轮。禁止用旧结束事件判断新一轮。任务结束或异常时尝试删除会话，失败时保留中断记录。
4. 运行前后核对目录、角色、词义、日历、开关和 JAR 摘要。运行环境使用不同的元数据库和端口，仅绑定 127.0.0.1，关闭外部推理、真实投递、生产回调和反馈学习。操作人单独确认业务时钟、进程启动参数、实际制品和数据来源。脚本无法仅凭 JAR 摘要证明进程加载了该文件。
5. `plan.json` 包含 `primary` 和 `cells`。前者指向实验组名称，后者按名称保存 `build`（JAR 的 SHA-256）、`model`（A 或 B1）及 `mode`（OFF、SHADOW、ACTIVE）。同一候选至少登记 A 的 ACTIVE 和 B1 的三个模式，主组固定为候选 B1 的 ACTIVE。其他构建作为额外配对诊断，不能把开关差异当作版本收益。

## 2. 原始模型和人工对照

- A 组从相同源表和预先确定的业务字典建立人工对照。B 组从空白草稿调用 `model-suggestions`，先封存原始响应 B0。使用 `journeys.study.model_coverage` 核对字段主角色及预期的无附加过滤的原子聚合。函数输入为字段键到角色的映射、按业务字典确定的（聚合函数、字段键、单位）三元组列表及原始建议。额外项与缺失项分开，不能把所有额外建议都归为危险错误。业务粒度、时间、关系和精度仍需单独核验。
- 独立确认有依据的候选后，通过已有采用接口和保存、发布流程得到 B1。不能在采集 B0 前先给 B 组加指标或单位。保留采用、改名、补单位、补指标、调整粒度等增量，避免把人工补齐后的结果算成直接建模命中。公开问数接口只使用已发布模型。不可发布的来源保留未完成记录。
- 脚本以字典模拟审核时，只能报告建议、修正和机器耗时。人工净耗时要由实际管理员分组交叉测量。脚本不能证明源表标注、材料盲性、审批和敏感权限矩阵已经独立验收。

## 3. 运行

以下命令中的路径、构建和端口按实际隔离环境替换。先用开发包完整预演，保留批次只登记一次。计划文件和输出在冻结目录之外。

```powershell
$lab = 'D:/validation/generalization'
python -B scripts/p4/journeys freeze "$lab/input-pack" "$lab/frozen.json"
python -B scripts/p4/journeys screen "$lab/input-pack" "$lab/frozen.json" $(git rev-parse HEAD) "$lab/screen.json"
python -B scripts/p4/journeys register "$lab/input-pack" "$lab/frozen.json" "$lab/run01" "$lab/plan.json" --first
python -B scripts/p4/journeys panel "$lab/input-pack" "$lab/frozen.json" "$lab/run01" assisted 21431 "$lab/candidate.jar"
```

上例假设改动尚未提交，已有提交时请把 HEAD 换成开发前的基线。`screen` 在隔离侧检查 backend、frontend/src、config、deploy 下新增的生产文本。检查单轮完整问法、评测包文件标记及可选的冻结 `guard-terms.txt`（每行一个至少三个字符的业务特有词），另与现有开发问句逐句去重。报告仅含匿名文件顺序和数量，文件序号为候选路径排序后从 1 起算。命中疑点须独立复核。跨行拼接、同义改写、词义泄漏和动态配置需另行评审，扫描通过不能证明完全没有硬编码。

每次 `panel` 只运行一个已登记的组。先为该组准备同一原始数据快照及指定模型，再依次运行其余组。重复组、材料有变化、身份或开关不匹配、会话事件跳号以及缺少轮次都会阻止正常出报告。运行失败不能用另一批运行冒充首测。复测新建输出目录，省略 `--first`，原首次登记材料应限制写入。

```powershell
python -B scripts/p4/journeys study "$lab/input-pack" "$lab/frozen.json" "$lab/run01" "$lab/review01.json"
```

- 登记先写首次占位，再写 `registered.json`。与 `matrix --first` 共用材料摘要占位，同一批不对各组重复登记首次。
- 每个组保留 `started.json`、`observations.jsonl` 与 `result.json`。单轮沿用 P4 评分，要求排序但查询缺排序、未经说明的截断会降至待复核；数字不符仍为错误执行。多轮任一步错查，整段记错误执行。任务全对才记正确。
- 汇总时按冻结材料重新判定每道题和每轮，核对采集摘要和完整性。只在主候选 B1 上逐轮对照 OFF 与 SHADOW。汇总的 `regressions` 表示该组正确、主组失分的单轮编号。只有固定模型和模式时才能解释为版本变化。
- `study` 返回 0 表示完成核查且 `safetyPassed` 为真，1 表示候选出现错查、误推、未决、运行失败或影子差异，缺少材料等错误需先修复。未命中仍单列为覆盖缺口。该标志不涵盖人工建模效果、全量语义等价、真实用户授权或上线资格。
- 测试命令为 `python -B -m unittest discover -s scripts/p4` 和 `python -B -m unittest discover -s scripts/p4/tableqa`。合成故障包括评分篡改、遗漏指标、重复事件、丢失排序、错误数字及首次覆盖。
