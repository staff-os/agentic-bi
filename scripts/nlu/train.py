"""仅用自编练习语料训练多语言意图小模型。只依赖 Python 3.10+ 标准库。"""
import argparse
from collections import Counter
from hashlib import sha256
import json
from math import exp, log, sqrt
from pathlib import Path
import random
import re

ROOT = Path(__file__).resolve().parent
LABELS = 'CHAT HELP DISCOVERY METADATA UNKNOWN QUERY ANALYSIS REPORT'.split()
LANGS = ('ZH', 'EN', 'MIXED')
SUBJECTS = {
    'ZH': ('发票金额', '配送笔数', '收入', '投诉率', '成交额', '订单数', '工资'),
    'EN': ('invoice amount', 'deliveries', 'revenue', 'complaint rate', 'sales', 'orders', 'GMV'),
}
SEED = 20261228
EPOCHS = 30


def corpus(name):
    for row in (ROOT / name).read_text(encoding='utf-8').splitlines():
        if row and not row.startswith('#'):
            lang, label, items = row.split(' ', 2)
            for text in items.split('|'):
                yield lang, LABELS.index(label), text


def expand():
    # 先按语言和意图划分句式，再只在训练集内交叉替换名词。
    samples = {}
    for lang, label, text in corpus('training.txt'):
        examples = [(lang, text)] if '{}' not in text else [
            (lang if lang == family else 'MIXED', text.format(term))
            for family, terms in SUBJECTS.items() for term in terms]
        for language, example in examples:
            if samples.setdefault(example, (language, label)) != (language, label):
                raise ValueError('训练标签冲突')
    counts = Counter(samples.values())
    for language in LANGS:
        for label in range(len(LABELS)):
            if counts[language, label] < 30:
                raise ValueError('训练问法不足')
    return [(language, label, text) for text, (language, label) in samples.items()]


def features(text):
    # 英文词与中文、拉丁字母跨字片段共用空间。与 JVM 实现保持相同的字母范围。
    s = ' '.join(re.findall(r'[a-z0-9]+|[\u3400-\u9fff]+', text.lower()))
    pieces = {'w:' + word for word in re.findall('[a-z]+', s)}
    s = '^' + s + '$'
    for n in (1, 2, 3):
        for i in range(len(s) - n + 1):
            if s[i:i+n].strip(' ^$'):
                pieces.add('c:' + s[i:i+n])
    return sorted(pieces)


def encode(text, weights):
    terms = [key for key in features(text) if key in weights]
    norm = sqrt(sum(weights[k][0] ** 2 for k in terms))
    return [(weights[k][0] / norm, weights[k][1]) for k in terms]


def predict(vector):
    scores = [0.] * len(LABELS)
    for value, row in vector:
        for i, weight in enumerate(row):
            scores[i] += value * weight
    maximum = max(scores)
    scaled = [exp(score - maximum) for score in scores]
    total = sum(scaled)
    return [score / total for score in scaled]


def train(samples):
    freq = Counter(key for _, _, s in samples for key in features(s))
    weights = {key: ((1 + log((1 + len(samples)) / (1 + count))) *
                     (2 if key.startswith('w:') else 1), [0.] * len(LABELS))
               for key, count in sorted(freq.items()) if count >= 2}
    # 过采样低频意图，避免替换了业务名词的问法挤占所有梯度。
    grouped = {label: [] for label in range(len(LABELS))}
    for _, label, text in samples:
        grouped[label].append(encode(text, weights))
    rng = random.Random(SEED)
    for epoch in range(EPOCHS):
        batch = [(label, rng.choice(group)) for label, group in grouped.items()
                 for _ in range(400)]
        rng.shuffle(batch)
        rate = 1.2 / sqrt(1 + epoch / 5)
        for label, vector in batch:
            grad = [rate * (int(i == label) - prob) for i, prob in enumerate(predict(vector))]
            for value, row in vector:
                for i, delta in enumerate(grad):
                    row[i] += value * delta
    return weights


def calibrate(rows, weights):
    scores = []
    for _, label, text in rows:
        probs = predict(encode(text, weights))
        first, second = sorted(probs, reverse=True)[:2]
        scores.append((label == probs.index(first), first, first - second))
    # 在开发材料上选择无误判且覆盖最大的一组双阈值，样本不足则只观察。
    best = (0, 1., 1.)
    for minimum in (.55, .65, .75, .85, .9, .95, .98):
        for margin in (.25, .4, .55, .7, .85):
            accepted = [ok for ok, confidence, gap in scores if confidence > minimum and gap > margin]
            if len(accepted) >= 12 and all(accepted) and len(accepted) > best[0]:
                best = (len(accepted), minimum, margin)
    return dict(total=len(rows), correct=sum(ok for ok, _, _ in scores), accepted=best[0],
                minimum=best[1], margin=best[2])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='仓库外的模型产物目录')
    out = parser.parse_args().output.resolve()
    if out.is_relative_to(ROOT.parents[1]):
        parser.error('模型包和校准报告不能写入仓库')
    out.mkdir(parents=True, exist_ok=True)
    samples = expand()
    dev = list(corpus('calibration.txt'))
    normalized = lambda s: tuple(features(s))
    if {normalized(s) for _, _, s in samples} & {normalized(s) for _, _, s in dev}:
        raise ValueError('校准材料与训练材料重复')
    weights = train(samples)
    calibration = {lang: calibrate([row for row in dev if row[0] == lang], weights)
                   for lang in LANGS}
    rows = ['nlu-intent/v1\tbi-intent-1', '\t'.join(LABELS)]
    for lang, info in calibration.items():
        rows.append(f'{lang}\t{info["minimum"]}\t{info["margin"]}')
    for key, (idf, row) in weights.items():
        rows.append('\t'.join([key] + [f'{v:.12g}' for v in [idf] + row]))
    data = ('\n'.join(rows) + '\n').encode()
    (out / 'intent.tsv').write_bytes(data)
    reference = 'Please explain weekly net value'
    report = dict(version='bi-intent-1', seed=SEED, epochs=EPOCHS, sha256=sha256(data).hexdigest(),
                  sources={name: sha256((ROOT / name).read_bytes()).hexdigest()
                           for name in ('training.txt', 'calibration.txt', 'train.py')},
                  labels=LABELS, features=len(weights), examples=len(samples),
                  training={lang: [sum(k == lang and i == j for k, i, _ in samples)
                                   for j in range(len(LABELS))] for lang in LANGS},
                  development=calibration, sanityInput=reference,
                  sanityScores=predict(encode(reference, weights)))
    summary = json.dumps(report, indent=2) + '\n'
    (out / 'calibration.json').write_bytes(summary.encode())
    print(summary)


if __name__ == '__main__':
    main()
