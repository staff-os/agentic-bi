# 业务口语的向量召回与本体校验

## 适用范围

沿用[业务词义建议与组合召回](ontology-evaluation.md)。为没有识别出明确指标的单轮问数增加只读建议，覆盖“原路退回去多少钱”“手头还有几件现货”等说法。先显示改写后的完整问题和口径，由用户决定是否点选。没有新增自动执行、直接生成 SQL 或学习用户原话的路径。

- **先看路由**。已有直答、已验证问句、明确选择、非 append 澄清、带前文的追问、归因计划沿用原路径。明确选规则引擎时不调用外部嵌入。允许向量的模型路径需要先回退到澄清。YAML 配置不会强制覆盖模型已给出的结果。
- **再判断词义**。原有字面命中和成功的动作组合优先。[规则解析器](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/RuleBasedQuestionParser.java) 从未匹配内容中取唯一、连续、3–32 字的中文片段。识别到的日期、维度、筛选不应进入替换范围。复合片段、排名、对比、排除、未知单位等可能使系统放弃向量建议。只有明确的来访、购买与比率线索同时成立时才将比例解释为转化。
- **向量检索**。[SemanticHintIndex](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/SemanticHintIndex.java) 通过现有 EmbeddingSettings 获取租户模型。对每个目标取其正例的最大余弦相似度。第一名须达到 `minimum`，且超过次高目标和任意可见反例至少 `margin`。默认分别为 0.68 和 0.025。分数并非概率。不同模型需用独立材料校准。
- **业务约束**。[HintResolver](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/HintResolver.java) 复核租户、数据集范围、可查询性、量纲、业务动作与当前有效口径。退款笔数、补货量、未支付订单、金额与人数混用等不能仅凭相似度使用已配置指标。只能建议一个目标，改写后再按规则解析并试编译。向量服务失败时保留前一步的结果，不能用向量绕过权限。没有可用信号时可能仍返回旧目录候选。
- **数据流**。使用管理员已配置的标准嵌入接口。普通目录检索沿用原来允许远端时传入问题的行为，新增检索另传受审示例及候选业务片段。片段过滤不提供完整脱敏保证。部署方应选用符合数据处理要求的模型端点。新索引仅在应用内存缓存示例向量，不记录问句向量、用户身份和密钥。缓存隔离包含租户、目录命名空间、模型、端点、维度、配置修订和可见示例。未对新增示例使用 pgvector。

## 启用和降级

1. 配置兼容的[向量模型](model-management.md)，使用允许向量的模型问数路径。设置 `bi.hints.entries`，沿用精确词组、主题、单位、域和证据要求。
2. 在 `bi.hint-vectors.profiles` 为每条映射填写相同的 `tenant`、`metric`、`caliber` 和受审的 `positive`、`negative` 业务描述。每组需同时有正反例，总数不超过 16 条，每条最多 80 字。单个可见目录超过 32 条时停止本次示例检索并回退，不截断竞争目标。演示配置有 5 个指标、20 条正例和 10 条反例，见 [application-dev.yml](../../backend/bi-app/src/main/resources/application-dev.yml)。
3. 新分支默认关闭。正式环境使用 `bi.hint-vectors.enabled=true`，开发和 e2e 配置可用 `BI_HINT_VECTORS_ENABLED=true`。先用默认 `BI_HINTS_MODE=SHADOW` 只记录差异，确认后用 `ACTIVE` 展示。恢复向量开关为 false 保留原本体建议，`BI_HINTS_MODE=OFF` 关闭所有本体建议。配置变更后重启。
4. 查看 `bi.hints.decisions` 下的 VECTOR 和 VECTOR_ABSTAIN，以及 `bi.hints.vector.failures`。没有配置端点时不会调用新服务。热缓存时额外一次片段嵌入请求，冷缓存时还需一次批量示例请求，超时沿用当前嵌入服务设置。影子模式也有调用成本。

## 复现

使用本地推理服务完成验证。模型文件和 Python 环境放在仓库外。Java 应用不依赖 Python。下载 [Xenova/bge-small-zh-v1.5 固定版本](https://huggingface.co/Xenova/bge-small-zh-v1.5/tree/75c43b069aac4d136ba6bc1122f995fedcfd2781) 的 `tokenizer.json` 和 `onnx/model_quantized.onnx` 到同一目录。脚本核对权重 SHA-256，使用 CPU 推理，取首个 token 的 512 维向量并归一化。实测 Python 3.12、onnxruntime 1.32.0、tokenizers 0.21.4、numpy 2.5.5。

将 BI_EVAL_BGE_DIR 设为模型文件所在目录，在仓库根目录另开服务，第二个终端在 backend 下运行测试。测试环境仅接受本机端口，不携带真实模型密钥。

```powershell
python -B scripts/eval_bge.py "$env:BI_EVAL_BGE_DIR" --port 18367
```

```powershell
$env:BI_EVAL_BGE_PORT='18367'
.\mvnw.cmd -pl bi-app -am test "-Dtest=HintResolverTest,SemanticHintIndexTest,QuestionEvaluationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

在 `backend/bi-app/target/question-eval` 查看 `dense.md` 逐题判定和 `composed-control.md`、`embedding-control.md`、`hybrid.md` 三份旧题报告。未设置端口时跳过真实向量评测。生产部署的聊天模型未参与本次对照。

浏览器测试使用隔离的 e2e profile 与已构建的前端及后端。在 e2e 目录一次性设置下面的测试变量。聊天端点故意指向只实现 embeddings 的回环服务，它对聊天请求返回 400，用于检验模型失败后的真实路由。不要给测试服务传入供应商凭据。

```powershell
$env:BI_PLATFORM_LLM_ENABLED='true'
$env:BI_LLM_BASE_URL='http://127.0.0.1:18367/v1'
$env:BI_LLM_MODEL='fixture-no-chat'
$env:BI_LLM_API_KEY='fixture-only'
$env:BI_EMBEDDING_URL='http://127.0.0.1:18367/v1/embeddings'
$env:BI_EMBEDDING_MODEL='bge-small-zh-v1.5'
$env:BI_EMBEDDING_KEY='fixture-only'
$env:BI_HINT_VECTORS_ENABLED='true'
$env:BI_PGVECTOR_ENABLED='false'
$env:E2E_CUCUMBER_TAGS='@vector-hints'
npm run e2e
```

## 如何比较

对照试验通过 AgentService 提交原问题，在同一会话用实际返回的选项确认，再比对执行查询。反例在另一个新会话提交。固定规则解析器输出，测试适配器只在后两组模拟允许远端嵌入的澄清入口，排除聊天模型随机性的干扰。真实浏览器场景另外检验模型回退路径。三组的确定性词表、组合逻辑、权限和编译器相同。

| 方案 | 允许的召回方式 |
| --- | --- |
| 上一版组合召回 | 本地字符向量、原词表及组合规则 |
| 普通向量 | 同样的组合规则，原指标目录改用真实 BGE 嵌入 |
| 联合判断 | 普通向量加上受审正反例、分差、单位与业务动作复核、改写及试编译 |

完整通过指正例前三项含目标、模拟点选后实际查询条件正确、反例继续澄清且不出现指定禁选目标。测试不要求用户一定点击第一名。禁选只检查每个反例标注的指标，其他选项的业务合理性仍需抽检。不能把组合通过率直接解释为所有用户的问数正确率。

- 统一 [307 题](question-evaluation.md)、[原 140 组](ontology-evaluation.md)及其期望保持不变。
- [新增 30 组开发题](../../backend/bi-app/src/test/resources/eval/hint-dense.txt)在开发前冻结。首轮联合路径仅完整通过 11 组，还使 4 道旧题没有可选项。随后修正低置信度行为、限制跨业务动作替换、区分付钱动作与金额单位。开发题用于诊断，最终成绩属于回归结果。
- [定稿后 20 组](../../backend/bi-app/src/test/resources/eval/hint-blind.txt)在主要功能完成后编写，未用结果调整本轮参数。新 50 组的正例均不含原 47 个配置短语，测试还核对了完整问题不与配置正反例相同。所有题目由开发侧按演示业务编写，与示例有语义重合，不能等同于第三方盲测或生产流量。

## 当前实测基线

保留原题集和判定标准，反例仍须返回澄清且不出现禁选指标。合入对话分流后，`dev03/04/08/19/35/36` 和 `reserve27/35/36` 共 9 组反例路由至对话引导（不执行取数），不再进入澄清分支。当前三套方案的对照成绩如下：

| 题集 | 组合召回 | 普通向量 | 向量与本体联合判断 |
| --- | ---: | ---: | ---: |
| 统一 307 题正确（ACTIVE） | 307/307 | 307/307 | 307/307 |
| 统一 307 题错误执行 | 0/307 | 0/307 | 0/307 |
| 原 140 组 | 120/140 | 121/140 | 125/140 |
| 新口语 50 组（含定稿后 20 组） | 1/50（0/20） | 1/50（0/20） | 39/50（14/20） |
| 全部 190 组完整通过 | 121/190 | 122/190 | 164/190 |

**提升集中在选中指标后能否继续查对。** 组合召回相对提升 43 组，且新口语 50 组无违反标注的执行；联合判断会提出可解析的完整改写供用户确认，避免将未识别口语残留进二次澄清。默认影子输出 `rules.md` 保持 **305/307** 正确、错误执行 **0/307**。原开发组 `dev31` 的反例直答未经过向量分支。普通对照题与正反例组分别统计，不能直接合并为线上准确率。

### 仍有风险

- **反例误导**。blind03 问“客人拿回去的赠品一共多少”，仍将退款金额排第一，未直接取数。评测统计的是整条回答链路，包括未获得新建议时的原目录候选。
- **口语表达未覆盖**。dense07、09、17、18、28 及 blind07、08、11、19 未提供指定目标。包括“库房里还躺着多少货”“没卖完的货有多少”“总共卖出多少块钱”“商品还剩多少个”等。不能直接把每一种商品计数单位都换算成件。
- **目标排在第一也可能查不出来**。blind12 的“生意一共做了多大”点选后仍再次澄清。原有 novel18、holdout06、holdout09、holdout15 也仍未完整通过。
- **改写有损失信息的可能**。规则只能保护已经识别的条件，无法保证识别所有企业术语和特定人群。用户确认前必须能核对改写。建议先影子验证，收集经授权的独立业务样本，再评估是否开放。

### 验证边界

本地执行了 Java 定向测试、Spotless、Checkstyle、前端检查与生产构建、E2E 类型及步骤检查。真实 BGE 浏览器测试覆盖“上月各渠道原路退回去多少钱”在聊天服务失败后回退、显示完整改写、选择退款金额并返回渠道分组。其他浏览器测试使用已有本地替身。没有使用真实企业数据、生产聊天模型、远端向量库或真实供应商密钥，未部署或改变任何租户的线上模型配置。
