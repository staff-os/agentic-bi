"""组装可传给训练进程的最小材料。此脚本没有盲测输入选项。"""
import argparse
from collections import Counter
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'experiments'))
from corpus import Example, LABELS, LANGS, digest, external, extra, key, save, styled

SEED = 20261222
PACKAGE = 'bi-e5-intent/2.2'
# 名词不决定意图。同一主题在每种意图中轮换出现。
TOPICS = {
    'zh': ['上架耗时', '退换率', '维修费用', '进站客流', '受理笔数', '入驻率', '日均产能', '平均等位时间'],
    'en': ['resolution time', 'delivery accuracy', 'water usage', 'monthly rent',
           'signups', 'on-time arrivals', 'staff turnover', 'seat occupancy'],
}


def pairs():
    seen = Counter()
    for line in (HERE / 'pairs.txt').read_text(encoding='utf-8').splitlines():
        if not line or line.startswith('#'):
            continue
        label, expressions = line.split(' ', 1)
        for lang, template in zip(LANGS, expressions.split('|'), strict=True):
            index = seen[lang, label]
            seen[lang, label] += 1
            choices = ('zh', 'en') if lang == 'mixed' else (lang,)
            for source in choices:
                topics = TOPICS[source]
                for topic in (topics[index % len(topics)], topics[(index + 3) % len(topics)]):
                    text = template.format(topic)
                    if lang == 'mixed' and not any('\u4e00' <= ch <= '\u9fff' for ch in text):
                        continue
                    yield Example(lang, LABELS.index(label), text)


def partitions():
    train, dev, calibration = styled()
    seen = {key(row.text): row.label for row in train}
    for group, filename in [(dev, 'selection.tsv'), (calibration, 'calibration.tsv')]:
        group.extend(extra(HERE / filename))
        for row in group:
            k = key(row.text)
            if not k or k in seen:
                raise ValueError(f'{filename} 与其他材料重复')
            seen[k] = row.label
    # 不将模板增强用于开发或校准。手写多样问句在训练时获得更高采样权重。
    data = [(r, 0) for r in train]
    for source, items in [(1, extra(HERE / 'varied.tsv')), (2, pairs())]:
        for r in items:
            k = key(r.text)
            if k in seen:
                if seen[k] != r.label:
                    raise ValueError('同文标签冲突')
                continue
            seen[k] = r.label
            data.append((r, source))
    for part in ([r for r, _ in data], dev, calibration):
        for lang in LANGS:
            if {r.label for r in part if r.lang == lang} != set(range(len(LABELS))):
                raise ValueError('语言或类别缺失')
    return data, dev, calibration


def build(root, base):
    from transformers import AutoTokenizer
    data, dev, cal = partitions()
    tokenizer = AutoTokenizer.from_pretrained(base, local_files_only=True)
    records = [(x, k) for x, k in data] + [(x, -1) for x in dev]
    tokens = tokenizer(['query: ' + x.text for x, _ in records], truncation=False)['input_ids']
    if max(map(len, tokens)) > 96:
        raise ValueError('问句过长，禁止截断')
    # 只导出训练和开发的词元。双阈值校准与盲测始终在本机。
    payload = dict(schema=PACKAGE, labels=LABELS, seed=SEED, pad=tokenizer.pad_token_id,
                   n=len(data), ids=tokens, y=[x.label for x, _ in records],
                   lang=[LANGS.index(x.lang) for x, _ in records],
                   source=[k for _, k in records], base=digest(base / 'model.safetensors'))
    save(root / 'fit.json', payload)
    summary = dict(training=len(data), dev=len(dev), calibration=len(cal),
                   counts=Counter(k for _, k in data), sha256=digest(root / 'fit.json'),
                   labels=LABELS, seed=SEED, pad=tokenizer.pad_token_id)
    save(root / 'data.json', summary)
    print(summary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=external)
    parser.add_argument('base', type=external)
    args = parser.parse_args()
    build(args.root, args.base)
