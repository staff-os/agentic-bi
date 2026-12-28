# 本地意图模型 bi-intent-1

只学习八类意图的分布。它没有业务目录、用户身份或 SQL 执行能力。模型得分不能授予查询权限，也不能作为意图正式准入的证据。

## 构建

在仓库根目录使用 Python 3.10 或以上版本，仅需标准库。指定仓库外空目录，重复运行会覆盖同名产物。

```powershell
python -B scripts/nlu/train.py "$env:TEMP/bi-local-intent"
Get-FileHash "$env:TEMP/bi-local-intent/intent.tsv" -Algorithm SHA256
```

- `intent.tsv` 只含版本、标签表、三组阈值、字词特征及数值权重。应用装载时核对该文件的 SHA-256。切换版本时重新校验，勿把产物放进 Git。
- `calibration.json` 记录脚本和语料摘要、训练数量、标签顺序、模型摘要、开发集校准结果及一条跨实现分数核对输入。应在相同 Python 版本和运行环境复现。浮点库差异可能改变末位。
- Java 的 `LocalIntentModel` 在进程内读取 UTF-8 权重文件并推理，无需 Python 服务。训练和 Java 共同使用小写拉丁字母、阿拉伯数字与常用汉字区间，特征包括字符 1–3 元组和英文词。输入中不在词表里的特征不贡献分数。语言未知时双阈值均为 1，不接受自动判断。

## 训练范围

`training.txt` 和 `calibration.txt` 是本次自行编写的合成练习材料。每行先给语言、意图，随后用竖线分隔同类问法。只在训练集中把 `{}` 替换为不同主题的中英文名词，形成混合表达。合成数量包含同一模板的改写，不代表独立业务问题数量。未抽取用户会话、验收题或业务行。

训练时按文档频率加权，英文词特征权重乘二，向量归一化后按意图均衡抽样。用固定随机种子执行 30 轮多分类交叉熵随机梯度下降。每类权重由训练样本学习。应用侧用同一特征顺序和 Softmax 计算八个分数。

每种语言用 64 条独立编写的开发表达，在固定网格中选择首位分数和首两位分差阈值。两者必须分别严格大于对应阈值。优先保留开发集上已接受样本零错分且覆盖最大的组合，接受不足 12 条时只观察。这里的零错分是选阈值的条件，不能推算为线上准确率。未知业务、低覆盖类别和否定范围仍须独立检验。

阶段 2 不处理槽位、跨轮引用、词义审批和成员授权。语料、特征、标签或量化方式如有变更，须重新训练和校准，升级版本标识，并保留上一版摘要及独立验收记录。

## JVM 独立预测

先在 `backend` 执行 `.\mvnw.cmd -B -ntp -pl bi-app -am compile`。以下命令在仓库根目录执行，`$inputs` 和 `$predictions` 指向仓库外的独立输入及全新输出路径。

```powershell
$cp = "backend/bi-app/target/classes;backend/bi-agent/target/classes"
& "$env:JAVA_HOME/bin/java.exe" -cp $cp scripts/nlu/Predict.java "$env:TEMP/bi-local-intent/intent.tsv" $inputs $predictions
```

输入为无表头 UTF-8 TSV，三列依次是语言（zh、en、mixed）、标注和原文。标注只留给单独的评分程序，预测器只读取第一列和第三列。输出按原顺序记录首选意图、得分、首两名分差和是否通过双阈值。拒判仍保留首选，不能从宏平均 F1 中删除。脚本以新建方式写文件，不能覆盖首测。不同部署平台需调整类路径分隔符。运行方式、独立测试的边界和回退见[实施说明](../../docs/design/multilingual-intent.md)。
