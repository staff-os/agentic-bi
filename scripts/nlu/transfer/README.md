# E5-base 中文保持与跨行业实验

[上一轮训练说明](../modelscope/README.md) · [阶段 2.2 材料生成](../e5/README.md)

本目录只运行离线分类实验。推理输入是单个问句及其给定语言。输出是候选意图和是否接纳，不能用于授权 SQL、分析或投递。权重、训练包、盲题及逐题文件全部放在仓库外。

## 1. 版本与材料

使用魔搭阶段保留的 `multilingual-e5-base`、`run-base/top.safetensors`、`run-base/features.safetensors`、`heads/tuned.safetensors`、`locked.json`。上轮基线为只在项目问法上训练的 `tuned`，排除 Gretel 补充问句。原始编码器 SHA-256 固定在 [ms_encoder.py](../modelscope/ms_encoder.py)，上轮增量摘要固定在 [train_gpu.py](train_gpu.py)。

- 在 2.2 B 的冻结源码快照上恢复 4,989 条训练问法。可以按 2.2 说明用 `scripts/nlu/e5/recheck/prepare.py` 恢复相同布局，不能换成 2.2 A 或使用打乱后的顺序。
- `field.tsv` 增补 768 条手写合成训练问法，中文 384，英文和混合各 192。`contrast.txt` 用受控主题替换增加 266 条对照。手写与模板派生分开计数。新增训练不读历史测试标签。
- `decide.tsv` 和 `calibrate.tsv` 各新增 192 条，连同原有资料分别得到 528 条开发题和 576 条校准题。用规范化文本检查重复和标签冲突。只在开发集定训练轮次、温度和组合权重。校准只确定是否采纳，拒绝后仍使用原始首选计算宏 F1。

## 2. 运行顺序

以下命令在仓库根目录执行。需要 PyTorch、safetensors、Transformers 和可用的原始分词器，参见[上一轮环境](../experiments/requirements.txt)。本机为 Python 3.12，单卡训练进程使用 Python 3.14、PyTorch 2.14 CUDA 13.2、Transformers 5.24.1。用全新目录存放每一次试验，不能覆盖首次成绩。

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$env:HF_HUB_OFFLINE = '1'
$env:TOKENIZERS_PARALLELISM = 'false'
$p = 'scripts/nlu/transfer'
$r = 'D:/experiments/new-transfer'
$prior = 'D:/experiments/modelscope'
$snap = 'D:/experiments/e5/round-b/snapshot'
New-Item -ItemType Directory $r
python -B -m unittest discover -s $p
python -B "$p/transfer_data.py" $r $prior $snap
```

训练机器只需要下列文件。将两份 Python 文件放在同一工作目录，或保持仓库原有相对路径。模型和训练词元放在该次训练的独立目录。

| 本机文件 | 训练端相对路径 |
| --- | --- |
| `scripts/nlu/transfer/train_gpu.py` | `train_gpu.py` |
| `scripts/nlu/modelscope/ms_encoder.py` | `ms_encoder.py` |
| `$prior/multilingual-e5-base/` | `multilingual-e5-base/` |
| `$prior/run-base/top.safetensors` | `top.safetensors` |
| `$r/tokens.json` | `tokens.json` |

每个训练进程只暴露一张有至少 8 GiB 空闲显存的 GPU，分配器上限为该卡总容量的 25%。在断网容器内，从训练目录运行以下两个命令，可使用不同 GPU 并发。训练包只含训练与开发词元、划分和标签，仍按受控输入处理，不上传校准题和盲题。

```bash
python -B -u train_gpu.py . retain
python -B -u train_gpu.py . broaden
```

将 `retain/`、`broaden/` 带回本机实验目录，核对源文件、训练包、增量权重和训练表示的 SHA-256。先运行 lock，核对交付的两份权重在本机和训练机上重放的开发集标签一致。每个微调分支的结果张量依次为 768 维表示、8 个意图原始分数、2 个动作原始分数。不能先归一化再交给动作门槛。

```powershell
python -B "$p/experiment.py" lock $r $prior $snap --threads 6
python -B "$p/experiment.py" predict $r $prior $snap --batches "$r/batches.json" --threads 6
python -B "$p/experiment.py" score $r $prior $snap --batches "$r/batches.json"
```

## 3. 批次契约和验收

`batches.json` 为数组。每批包含独立的 `name`、`inputs`、`gold`、`previous`，按需要增加 `facets` 和 `domains`。使用仓库外的绝对路径。批次名只用英文、数字和连字符。示意结构如下。

```json
[
  {
    "name": "unseen",
    "inputs": "D:/experiments/blind/inputs.tsv",
    "gold": "D:/experiments/blind/gold.tsv",
    "previous": ["D:/experiments/history/inputs.tsv"],
    "facets": "D:/experiments/blind/facets.tsv",
    "domains": "D:/experiments/blind/domains.tsv"
  }
]
```

所有文件为无表头 UTF-8 TSV。输入三列依次是无语义唯一编号、语言 zh/en/mixed、问句。金标、边界分类和行业三个文件各两列，以编号关联。previous 清单涵盖该批之前的所有题面，第三列必须是原问。握有金标的一方需要在首次预测前固定文件摘要。predict 只读取题面和历史题面，在所有批次封存后再由独立人员核对金标摘要并执行 score。

各批 `sealed.json` 记录输入、候选、预测和重叠项。full 保留原判，fresh 统一剔除与训练开发材料、旧题面或本批已出现问题规范化重复的记录。重复可能交叉，按 ID 并集排除。保留原始题数、排除后分母及首次差异。不能通过重新编写或删减低分题提高分数。

- original 为原 E5-base，retain 和 broaden 分别为两个新单模型，combined 为开发集预选的组合。guarded 是主验收方案，在组合基础上增加视图和动作一致性检查。最后两项原始 F1 相同。
- 先看每种语言、每个行业的八类宏 F1，再核对原正确回退、首选分数至少 0.90 的错误、固定 70% 覆盖率下的错判以及实际建议覆盖率。错误数据动作指真实意图无执行要求，却被接纳为取数、分析或报告。这不代表系统真的发起了取数。
- 历史成绩只按本次两版模型的相同题号配对。历史问法因新增训练材料被排除时，不能直接拿上次总分作对照。不得把样本外结果用于调整本次模型或阈值。
