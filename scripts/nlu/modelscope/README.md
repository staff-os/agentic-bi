# 魔搭模型和训练材料的独立实验

本目录是离线实验。沿用[阶段 2.2](../e5/README.md)第二轮的八分类标签、训练开发划分和问数基线。不能把新权重装入现有 Java TSV 分类器。没有修改线上路由。

## 材料来源

| 材料 | 用途 | 版本依据 |
| --- | --- | --- |
| [魔搭 multilingual-e5-base](https://www.modelscope.cn/models/intfloat/multilingual-e5-base) | 冻结向量与微调的两个对照 | 魔搭权重文件修订 `088d3774ae9b57546b720e2062eecbc85c84a02b`，模型页面标 MIT |
| [魔搭 Qwen3-Embedding-0.6B](https://www.modelscope.cn/models/Qwen/Qwen3-Embedding-0.6B) | 冻结编码器并训练意图分类头 | 魔搭权重文件修订 `5092237580d1545d466a2d454c09f18181c341ec`，模型卡标 Apache-2.0 |
| [魔搭 Gretel 合成 Text-to-SQL](https://www.modelscope.cn/datasets/gretelai/synthetic_text_to_sql) | 只从训练分片追加英语计数与聚合类表达 | [发布者说明](https://huggingface.co/datasets/gretelai/synthetic_text_to_sql)，Apache-2.0。保留来源并标注筛选及弱标注改动 |

权重和 Gretel 训练分片的 SHA-256 固定在 [ms_encoder.py](ms_encoder.py) 与 [ms_materials.py](ms_materials.py)。保留作者和许可信息，分发衍生产物前另核查对应版本的许可及 NOTICE。仓库不保存第三方数据分片、提取的原文或模型权重。E5 输入带 `query: ` 前缀，采用非填充词元均值。Qwen 按[原作者示例](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B)使用任务说明和最后一个有效词元，未使用生成接口。禁止加载远程自定义代码。

## 复现顺序

以全新仓库外目录 `$r` 开始。准备 `$r/multilingual-e5-base`、`$r/Qwen3-Embedding-0.6B` 两个目录，分别放入魔搭模型原始配置、safetensors、分词器相关文件。只使用 `synthetic_text_to_sql_train.snappy.parquet`，放在 `$r` 下。不要取测试分片。另准备阶段 2.2 第二轮的脚本和权重快照 `$b`，需有 `snapshot/scripts/nlu`、`locked.json`、`fit.json`、`data.json`、`baseline`、`models22`、`heads`。固定独立盲题后按[前次说明](../e5/README.md)将原模型重放到 `$r/control`，先封存预测，暂不评分。旧题面清单要覆盖此前各轮，防止重复试题。

使用 Python 3.12、DuckDB 1.4.3 与[既有实验依赖](../experiments/requirements.txt)。实际训练端为 Python 3.14、PyTorch 2.14 CUDA 13.2、Transformers 5.24.1 和 safetensors 0.8.0。校准、检查及盲测使用本机 CPU。每一步出错立即停止，保留原始输出。

在可联网的准备环境运行 `python -B scripts/nlu/modelscope/tools/snapshot.py $r --download` 可按[文件清单](sources.json)获取缺失的模型及训练分片。省略 `--download` 仅校验本地文件。上游文件发生变化时不能直接替换，须单独记录另一版本。运行机器不需要登录魔搭或存储令牌。

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$p = 'scripts/nlu/modelscope'
$snap = "$b/snapshot"
$env:HF_HUB_OFFLINE = '1'
$env:TOKENIZERS_PARALLELISM = 'false'
python -B -m unittest discover -s $p
python -B "$p/ms_materials.py" $r $snap
```

材料程序只读取 `domain` 与 `sql_prompt`，不会执行公开分片中的 SQL。按领域分桶，先排除非聚合、写入、包含表名线索、敏感信息线索、过长和重复样本，再以文本摘要确定顺序，每领域最多两条。只视为 `QUERY` 弱标签，不把公共数据的原任务标签直接当作 BI 意图。每种底座使用同一份 4,989 条训练、336 条开发、384 条本地校准和 200 条补充样本。训练端接收训练、开发与补充材料的词元包，不包含校准集或盲题。

在隔离 CUDA 环境按底座各运行一次，每次只暴露一张卡。需要模型目录、对应的 `base-tokens.json` 或 `qwen-tokens.json` 和 `ms_encoder.py`。以下 `$r` 与 `$p` 代表该进程内实际可访问的目录。运行后将 `run-base` 和 `run-qwen` 整个目录带回本机，按清单验证摘要。

```powershell
python -B "$p/ms_encoder.py" base $r
python -B "$p/ms_encoder.py" qwen $r
```

E5 在原有训练集上更新最后三个编码层和一个八分类线性头，按开发集中最低语言宏 F1 选轮次。线性头只为编码器提供训练信号。比较时原始 E5、微调 E5、原始 Qwen 各自训练三次核岭分类器，正则系数统一为 0.3。两组分别不追加或追加 200 条公开训练样本。开发样本不能进入训练矩阵。开发集确定温度和全局融合比例，独立校准材料确定双阈值。数据动作要求三个视图都同意，其余至少两个同意。校准每个语种至少接纳 20 条、错误率至多 2%、接纳的错误数据动作零个，不满足则该组全部拒判。此处为单独的探索性校准策略，与旧模型的严格阈值不同，应按相同覆盖率另核对。

```powershell
foreach ($m in 'base','qwen') {
    python -B "$p/ms_local.py" $m $r $snap
}
python -B "$p/ms_compare.py" lock $r $snap
$inputFile = "$r/blind/inputs.tsv"
foreach ($m in 'base','qwen') {
    python -B "$p/ms_local.py" $m $r $snap --inputs $inputFile
}
python -B "$p/ms_compare.py" predict $r $snap --inputs $inputFile
python -B "$p/ms_compare.py" score $r $snap --inputs $inputFile --gold "$r/blind/gold.tsv" --facets "$r/blind/facets.tsv"
```

先复核训练端与本机开发集表示一致性，再锁定所有候选。输入的语言提示用于选择阈值。本程序不测试自动语言识别。预测封存后才可联表金标。所有模型共用 fresh 样本集合。高分误判按首选分数至少 0.90 统计，固定覆盖率按分数从高到低取前 70% 向下取整。两者均不具备业务执行授权。
