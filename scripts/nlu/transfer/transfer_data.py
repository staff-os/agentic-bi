"""沿用上轮 E5-base 的样本划分，增补中文、易混意图及混合语言样本。"""
import argparse
from collections import Counter
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'modelscope'))
from ms_materials import prepare

# 每个主题都出现在不同意图里，避免把主题直接学成意图。
SUBJECTS = {
    'zh': ('返修量', '日均派单数', '投递成功率', '服务费', '销售毛利', '满意度'),
    'en': ('repair volume', 'work orders', 'delivery rate', 'service fees', 'gross margin', 'CSAT'),
}
PROTECTED = 4989


def variants(lib):
    counts = Counter()
    for line in (HERE / 'contrast.txt').read_text(encoding='utf-8').splitlines():
        if line.startswith('#') or not line:
            continue
        lang, intent, pattern = line.split(' ', 2)
        if pattern.count('[数]') != 1 or lang not in lib.LANGS:
            raise ValueError('缺少语言或主题占位符')
        index = counts[lang, intent]
        counts[lang, intent] += 1
        for group in (('zh', 'en') if lang == 'mixed' else (lang,)):
            for offset in (0, 3):
                topics = SUBJECTS[group]
                text = pattern.replace('[数]', topics[(index + offset) % len(topics)])
                yield lib.Example(lang, lib.LABELS.index(intent), text)


def partitions(lib):
    data, dev, cal = lib.partitions()
    if len(data) != PROTECTED or len(dev) != 336 or len(cal) != 384:
        raise ValueError('基线必须是 2.2 B 的独立快照')
    occupied = {lib.key(x.text): x.label for x in [r for r, _ in data] + dev + cal}
    for path, group in [('decide.tsv', dev), ('calibrate.tsv', cal), ('field.tsv', data)]:
        for item in lib.extra(HERE / path):
            word = lib.key(item.text)
            if not word or word in occupied:
                raise ValueError(f'样本交叉或无内容 {path}')
            occupied[word] = item.label
            group.append((item, 3) if group is data else item)
    for item in variants(lib):
        word = lib.key(item.text)
        if word in occupied:
            if item.label != occupied[word]:
                raise ValueError('受控改写与原样本标签冲突')
            continue
        occupied[word] = item.label
        data.append((item, 4))
    for part in ([r for r, _ in data], dev, cal):
        for lang in lib.LANGS:
            if len({r.label for r in part if r.lang == lang}) != len(lib.LABELS):
                raise ValueError('语言或标签缺失')
    return data, dev, cal


def build(root, prior, lib):
    from ms_encoder import tokenize
    rows, dev, cal = partitions(lib)
    fitting = [r for r, _ in rows] + dev
    pack = tokenize(prior, 'base', [r.text for r in fitting])
    pack.update(labels=lib.LABELS, n=len(rows), source=[k for r, k in rows],
                lang=[lib.LANGS.index(r.lang) for r in fitting], y=[r.label for r in fitting])
    lib.save(root / 'tokens.json', pack)
    report = dict(train=len(rows), dev=len(dev), cal=len(cal), sources=Counter(pack['source']),
                  sha256=lib.digest(root / 'tokens.json'))
    lib.save(root / 'counts.json', report)
    print(report, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('prior', type=Path)
    parser.add_argument('snapshot', type=Path)
    args = parser.parse_args()
    lib = prepare(args.snapshot)
    build(lib.external(args.root), lib.external(args.prior), lib)
