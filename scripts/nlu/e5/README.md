# E5 意图实验 2.2 · 运行说明

代码仅在实验进程中加载，没有向 Spring Bean 注册模型。运行目录、训练包、权重和验收记录须在仓库之外。基础模型与上一轮一致，见[阶段 2.1 环境说明](../experiments/README.md)。本轮实际使用本地 Python 3.12、PyTorch 2.12 CPU、Transformers 4.57.6，训练容器使用 PyTorch 2.14 CUDA 13.2、Transformers 5.24.1。两端都用 safetensors 0.8.0。先确保基础权重和词元文件配套。

## 1. 原则和文件

| 模块 | 输入与输出 |
| --- | --- |
| [materials.py](materials.py) | 复用上一轮的训练数据，增加人工材料和同主题对照。为训练端写出训练、开发词元，校准集留在本机 |
| [fit_e5.py](fit_e5.py) | 冻结词嵌入，更新全部 12 个编码层和新分类头。输出两个微调包、模型摘要和开发表示 |
| [candidate.py](candidate.py) | 固定特征核岭、联合特征核岭、两种微调视图。校验原始模型和上一轮对照文件 |
| [policy.py](policy.py) | 用开发集选择固定配比和温度。用独立校准集选择每种语言的最低首选分数、首二名分差和动作一致性条件 |
| [evaluate.py](evaluate.py) | 锁定候选、单独预测、封存预测、最后按随机 ID 对照金标 |
| [recheck/prepare.py](recheck/prepare.py) | 第二轮将新增难例附到首轮脚本的独立副本，保留首轮快照与原始分母 |

训练和开发语料可以随代码审查。不可将独立题、历史问句或业务行加入训练。发布前需对现有租户权限、点选和回退重新验收。任何离线分类分数都没有取数权限。

## 2. 准备与训练

下面是本机文件布局示意。全部路径用绝对路径。示例从仓库根目录执行，`$prev` 指向已复现并锁定的阶段 2.1 实验。需要原开发集预选的 `contrast` 和扩充版 `style` 两套核岭参数及对应的 `lock.json`。

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$prev = 'D:/experiments/nlu21'
$root = 'D:/experiments/nlu22'
$base = "$prev/models/multilingual-e5-small"
$p = 'scripts/nlu/e5'
$env:HF_HUB_OFFLINE = '1'
$env:TOKENIZERS_PARALLELISM = 'false'
New-Item -ItemType Directory -Path "$root/baseline" -Force
Copy-Item "$prev/lock.json" "$root/baseline/"
foreach ($name in 'contrast','style') {
    Copy-Item "$prev/e5/$name.json","$prev/e5/$name.safetensors" "$root/baseline/"
}
python -B -m unittest discover -s $p
python -B "$p/materials.py" $root $base
```

训练端只需 `fit_e5.py`、`fit.json` 和本地基础模型。用独立目录，校验文件摘要，限制为一张空闲 GPU 并关闭外网。示例中 `$base` 和 `$root` 对应训练进程可见的目录。

```powershell
python -B "$p/fit_e5.py" $base $root --device cuda
```

CPU 可用 `--device cpu` 复现算法，浮点数、分数、最佳轮次可能不同。CUDA 路径要求仅暴露一张卡并有至少 5 GiB 余量，分配器限制为该卡显存的 12%。训练启动会新建 `models22`，不覆盖旧输出。将该目录带回本地，核对每个文件的 SHA-256。词元也属于敏感输入，正式环境不要向不受信任的机器传递材料。

## 3. 锁定、预测、开封

```powershell
python -B "$p/evaluate.py" lock $root --base $base
python -B "$p/evaluate.py" predict $root --base $base --inputs "$root/blind/inputs.tsv" --previous "$prev/blind/inputs.tsv"
python -B "$p/evaluate.py" score $root --inputs "$root/blind/inputs.tsv" --gold "$root/blind/gold.tsv" --facets "$root/blind/facets.tsv"
```

上面的 `--previous` 是历史题面清单，可连续传入多个文件。正式比较应包含所有历史批次，历史题面按三列 TSV 传递，第三列为原问。新输入为 `id / locale / text`，语言为 zh、en、mixed。金标和边界分组各两列，分别为 `id / intent` 与 `id / facet`。三份文件均无表头，独立洗牌。标签定义沿用阶段 2 的八个意图。各语言各类都需要有题。新题 ID 不得传给编码器。检查冻结清单并在预测封存后才允许读取金标。

`locked.json` 保留版本、源文件摘要、完整阈值和跨设备复核结果。`sealed.json` 锁定题面和预测摘要。`report.json` 中 full 是全量，fresh 排除与训练、开发、校准以及提供的旧题面完全相同的规范化文本。规范化查重不能检测所有同义复述。每轮均按原始首选标签计算 F1，包括拒判样本。分别记录首选分数至少 0.90 的错误、通过全部门槛的错误、错误数据动作和固定覆盖率下的错误。固定覆盖率取每组前 70% 向下取整。

## 4. 第二轮隔离

```powershell
$second = 'D:/experiments/nlu22-b'
python -B scripts/nlu/e5/recheck/prepare.py $second
$p = "$second/snapshot/scripts/nlu/e5"
Copy-Item "$root/baseline" "$second/baseline" -Recurse
python -B "$p/materials.py" $second $base
```

在全新目录按步骤 2、3 完成训练和封存，使用独立新题面，历史清单额外加入第一轮题面。若比较首轮和次轮模型对相同新题的结果，需在另一空目录复制首轮的 `fit.json`、`data.json`、`models22`、`baseline`、`heads`、`locked.json`。保持原脚本和锁文件不变，只执行 predict 与 score。配对时使用两次查重后的共同 ID 集，不回写首轮成绩。

当两组候选的预测都封存并完成独立评分后，按以下命令生成共同分母的对照。这里 `$replay` 是首轮候选预测第二套题的独立目录，`$questions` 是第二套冻结材料。配对区间按语言与意图分层、有放回抽样 2,000 次，使用同一组题号比较两个模型。

```powershell
python -B scripts/nlu/e5/recheck/paired.py $replay $second "$questions/inputs.tsv" "$questions/gold.tsv" "$second/paired.json"
```
