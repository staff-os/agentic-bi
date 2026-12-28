# E5-base 单模型蒸馏复验

[实验设计与结果](../../../docs/design/e5-base-distillation.md) · [上轮教师](../transfer/README.md) · [运行环境](../experiments/requirements.txt)

这些脚本只做离线八分类。沿用上轮 Python、PyTorch、Transformers、safetensors 和分词器环境。每次使用新的仓库外目录。模型、支持向量、输入词元、验收材料、预测和成绩留在受控目录。仓库内的 TSV 仅供训练、开发和校准。新行业由独立出题者编写并冻结，训练人员不接触验收题。

## 训练前

下文用 PowerShell。$tr 是上轮含 lock.json、各分支权重和历史预测的完整目录，$ms 是含 multilingual-e5-base 的魔搭实验目录，$snap 是 2.2 B 的源码和材料快照。缺少已冻结的资产时不能直接用新下载的同名模型替换。

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$env:HF_HUB_OFFLINE = '1'
$env:TOKENIZERS_PARALLELISM = 'false'
$p = 'scripts/nlu/distill'
$r = 'D:/experiments/new-distill'
$tr = 'D:/experiments/new-transfer'
$ms = 'D:/experiments/modelscope'
$snap = 'D:/experiments/e5/round-b/snapshot'
New-Item -ItemType Directory $r
python -B -m unittest discover -s $p
python -B -m unittest discover -s "$p/tools"
python -B "$p/pack.py" $r $tr $ms $snap
```

按 manifest.json 的相对路径和摘要准备 GPU 工作目录。放入清单本身、$r 的 tokens.json 和 support.safetensors、本目录的 student.py 和 distill_gpu.py、上级 modelscope 的 ms_encoder.py。复制 $ms 的 multilingual-e5-base 目录，将其同级的 run-base/top.safetensors 和 heads/tuned.safetensors 放在 GPU 工作目录根部。清单中 retain、broaden、heads 下的其余文件来自 $tr，保持相对路径。只发送所列文件和底座，不能携带验收目录。校准材料留在本机。

每个进程只暴露一张空闲显存至少 8 GiB 的 GPU。用离线容器，训练进程限制为单卡显存的 25%。先生成训练集软标签，再运行三个学生。direct9 使用同一初始权重和硬标签，不加入此次蒸馏损失。

```sh
python -B distill_gpu.py . teacher
python -B distill_gpu.py . direct9
python -B distill_gpu.py . distill9
python -B distill_gpu.py . distill12
```

将 teacher.json、soft.safetensors 和三个学生输出目录按原路径带回 $r，逐文件复核摘要。以下命令对照教师开发预测，重放 CPU 与 GPU 开发集，校准并锁定候选。三个学生都需 720 条首选完全相同、最小余弦相似度不低于 0.999。

```powershell
python -B "$p/run.py" reference $r $tr $ms $snap
python -B "$p/run.py" lock $r $tr $ms $snap
```

## 预测和评分

按[上轮格式](../transfer/README.md)在 $r 下准备 batches.json 数组。每项有 name、teacher_name、inputs、previous、gold，可附 domains、facets。inputs 每行三列，用制表符分隔匿名 ID、语言、文本。其余标注文件各为 ID 和标签两列，不加表头。previous 是按时间在该批之前的评测输入文件路径数组。先冻结输入和所有标注的摘要，预测阶段不开放金标。比较时用双方共同的去重分母。

- A 批使用 fresh / fresh。将 $tr 中的 lock.json、counts.json、tokens.json、broaden、retain 和 heads 复制到 $r/teacher。另备 teacher-inputs.json 数组，仅含 A 的 name、inputs、previous。
- 历史批使用 historyTransfer / unseen，historyMS、history22b、history22a、history21 分别使用同名教师批次。直接读取上轮封存预测。
- B 批使用 second.json 单个对象，name 为 second，previous 追加 A 题面，放在独立目录 blind2。先锁定复核规则，再开放 B 输入。对 A 和历史批的复核结果只记作复测。

```powershell
python -B scripts/nlu/transfer/experiment.py predict "$r/teacher" $ms $snap --batches "$r/teacher-inputs.json"
python -B "$p/run.py" predict $r $tr $ms $snap
# 全部批次写入 sealed.json 后再关联金标
python -B "$p/run.py" score $r $tr $ms $snap
python -B "$p/reliability/prepare.py" $r $tr $ms $snap
python -B "$p/reliability/audit.py" lock $r $tr $ms $snap
python -B "$p/reliability/audit.py" predict $r $tr $ms $snap
# 再次确认封存，开放第二批金标
python -B "$p/reliability/audit.py" grade $r $tr $ms $snap
python -B "$p/tools/paired.py" $r
```

最后一条命令复核训练源码、权重和预测摘要，逐条检查新增错误、误接纳及复核是否改变首选。A、B 各自目录需有出题时封存的 SHA256SUMS，每行用两个空格分隔小写 SHA-256 和文件名，题面和标注放在同一目录。发现摘要不符时另开新目录排查，保留首测。

## 导出和计时

```powershell
python -B "$p/tools/infer.py" export "$r/bundle" $r
python -B "$p/tools/infer.py" export "$r/bundle12" $r --review
python -B "$p/tools/bench.py" $r $tr $ms "$r/blind/inputs.tsv"
python -B "$p/tools/bench.py" $r $tr $ms "$r/blind2/inputs.tsv" --second
python -B "$p/tools/bench.py" $r $tr $ms "$r/blind/inputs.tsv" --replay
'Show total invoice value by month' | python -B "$p/tools/infer.py" predict "$r/bundle12" $ms --lang en
```

bundle 为开发集预选模型，bundle12 包含附加复核。推理只需脚本依赖、对应学生包和 $ms 下的本地底座。支持 zh、en、mixed，最多 512 字符、160 词元。accepted 仅表示允许提供离线建议。复核分 reliability 与八分类最高分 confidence 分开保存。每组计时核验单条与批量的标签和接纳状态，首测、B 批、A 追加计时分别写入根目录、review、replay。
