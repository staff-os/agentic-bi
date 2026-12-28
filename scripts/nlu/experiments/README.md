# 阶段 2.1 离线意图实验

在项目根目录执行。所有命令使用仓库外的全新实验目录，独立输入、金标、模型、缓存和成绩均不提交。下文为 Windows PowerShell 示例。每步必须检查退出码，任一步失败时保留该次记录，在新目录重跑。不要复用旧成绩。

## 1. 模型与环境

本次使用 Python 3.12、PyTorch CPU、JDK 21。安装本目录的 [requirements.txt](requirements.txt)，建议先用对应平台的 CPU 轮子安装 torch。Java 仅用来运行阶段 2 分类器。准备以下公开的原始模型快照，每个目录至少包含 `config.json`、`model.safetensors`、`tokenizer.json`、`tokenizer_config.json` 和 `sentencepiece.bpe.model`。不加载远程 Python 代码。原始权重与实验分类头必须配套使用。

| 目录 | 固定来源 | 实验方式 |
| --- | --- | --- |
| `models/multilingual-e5-small` | [intfloat/multilingual-e5-small](https://huggingface.co/intfloat/multilingual-e5-small/tree/614241f622f53c4eeff9890bdc4f31cfecc418b3) | 依[模型说明](https://huggingface.co/intfloat/multilingual-e5-small)使用 `query: ` 前缀 |
| `models/xlm-roberta-base` | [FacebookAI/xlm-roberta-base](https://huggingface.co/FacebookAI/xlm-roberta-base/tree/e73636d4f797dec63c3081bb6ed5c7b0bb3f2089) | 使用原文，训练顶部两层与意图分类头 |

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$p = 'scripts/nlu/experiments'
$r = 'D:/experiments/nlu21-new'
$env:HF_HUB_OFFLINE = '1'
$env:TOKENIZERS_PARALLELISM = 'false'
python -B -m unittest discover -s $p
Push-Location backend
.\mvnw.cmd -B -ntp -pl bi-app -am compile
Pop-Location
```

将原有 Java 模型包放到 `$r/current.tsv`。如果没有，按[阶段 2 说明](../README.md)在仓库外重训，核实摘要后复制。本次原始包 SHA-256 为 `316aec13823dbe67bee6f754b242c3c13f69d506a4ca2ae331df454b2e9f6c5e`。

## 2. 训练、开发与校准

```powershell
foreach ($variant in 'matched','extra','style') {
    python -B "$p/compare.py" $variant $r
}
foreach ($m in 'e5','xlmr') {
    python -B "$p/encoder.py" train $m $r --threads 5
    python -B "$p/contrast.py" train $m $r --threads 5
    python -B "$p/contrast.py" train $m $r --threads 5 --style
}
python -B "$p/compare.py" calibrate $r
```

可选的 `encoder.py prepare e5 $r` 预先缓存旧模板的冻结层表示。实际首轮对 E5 使用了此步骤，XLM-R 整批编码。训练时同时检查重放与原始编码器输出的误差。底层缓存只能用于相同代码、原始模型和训练材料。为了避免环境差异，每次新试验使用独立目录。

| 数据版本 | Java 线性分类 | 两个 Transformer 的对应实验 |
| --- | --- | --- |
| 原始阶段 2 | `current`，原始包保持不变 | 无 |
| 旧模板限量展开 + 576 条新增手写问题，去重后 2,065 条 | `matched` | `probe` 固定编码器，`tuned` 继续微调第 11、12 层和分类头 |
| 加 384 条跨意图最小对照，共 2,449 条 | `extra` | `contrast` 用冻结表示、微调表示或二者组合训练核岭分类器 |
| 再加入长短口语表达，去重后 2,917 条 | `style` | `style` 重训核岭分类器 |

开发集 144 条只用于选轮次和核参数。沿用 192 条原校准问法确定温度和分语言双阈值。候选按开发集三个语言中最低的宏 F1 选择，平分时比较三者之和。附加 `mean` 仅等权平均两份微调模型的校准概率，不参与挑选。核分类与线性分类同分母，但核分类的微调表示来自 2,065 条基础训练。不能把不同分类头和数据量同时变化的差值解释为单一因素的收益。

## 3. 封存预测后再评分

独立编写的 `inputs.tsv` 使用无表头 UTF-8 三列 `id / locale / text`，语言为 zh、en、mixed。金标 `gold.tsv` 使用两列 `id / intent`，独立乱序。输入 ID 不应携带类别。不对盲题改写、补标或替换内容，不用调参集替代盲题。训练和开发材料只从 [corpus.py](corpus.py) 列出的固定路径读取。

```powershell
$inputFile = "$r/blind/inputs.tsv"
python -B "$p/compare.py" prepare $r --inputs $inputFile
$cp = 'backend/bi-app/target/classes;backend/bi-agent/target/classes'
foreach ($model in 'current','matched','extra','style') {
    & "$env:JAVA_HOME/bin/java.exe" -cp $cp scripts/nlu/Predict.java "$r/$model.tsv" "$r/for-java.tsv" "$r/$model-java.tsv"
}
foreach ($m in 'e5','xlmr') {
    python -B "$p/encoder.py" predict $m $r --threads 5 --inputs $inputFile
    python -B "$p/contrast.py" predict $m $r --threads 5 --inputs $inputFile
    python -B "$p/contrast.py" predict $m $r --threads 5 --inputs $inputFile --style
}
python -B "$p/compare.py" seal $r --inputs $inputFile
python -B "$p/compare.py" score $r --inputs $inputFile --gold "$r/blind/gold.tsv"
```

`lock.json` 固定源文件、模型、阈值及开发集选型。Java 预测只接收语言、匿名编号和文本。这里使用盲题给定的语言提示，未测试语言自动识别。所有预测封存至 `predictions.json` 并记录摘要后才能关联金标。`results.json` 同时给出全量和排除规范化完全重复样本后的分数，逐语言核对 8 类 F1、混淆、拒判和相对原版的逐题改善与回退。无论是否拒判，首选标签都参加宏 F1。`accepted_action_risk` 是非执行问题被高置信度预测为数据动作的数量。分类实验不会真的查询或投递。
