"""构造训练、开发和校准三份材料，只把训练及开发词元交给训练进程。"""
import argparse
from collections import Counter
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'transfer'))
from transfer_data import prepare, partitions
from transfer_model import files, previous, read
from ms_encoder import digest, LABELS, tokenize
from safetensors.torch import save_file


def corpus(lib):
    data, dev, cal = partitions(lib)
    known = {lib.key(row.text): row.label for row in [x for x, _ in data] + dev + cal}
    if [len(data), len(dev), len(cal)] != [6023, 528, 576]:
        raise ValueError('请使用与上轮一致的基础快照')
    for filename, group in [('supplement.tsv', data), ('dev.tsv', dev), ('cal.tsv', cal)]:
        for row in lib.extra(HERE / filename):
            k = lib.key(row.text)
            if not k or k in known:
                raise ValueError(f'{filename} 与其他分区有重复')
            known[k] = row.label
            group.append((row, 5) if group is data else row)
    for item in counterfactuals(lib):
        word = lib.key(item.text)
        if word in known:
            if known[word] != item.label:
                raise ValueError('对照样本标注冲突')
            continue
        data.append((item, 6))
        known[word] = item.label
    return data, dev, cal


def counterfactuals(lib):
    topics = {'zh': ('当班完成量', '续费率', '平均签收时间', '门店客单价'),
              'en': ('daily throughput', 'renewal rate', 'receipt time', 'average basket size')}
    for line in (HERE / 'counterfactuals.txt').read_text(encoding='utf-8').splitlines():
        if line.startswith('#') or not line:
            continue
        lang, label, text = line.split(' ', 2)
        if text.count('[]') != 1 or lang not in lib.LANGS:
            raise ValueError('主题词位置或语言无效')
        terms = topics.get(lang, topics['zh'][:2] + topics['en'][2:])
        for term in terms:
            yield lib.Example(lang, lib.LABELS.index(label), text.replace('[]', term))


def verify(root, teacher, prior, snapshot, lib):
    lock = read(teacher / 'lock.json')
    if lock['identity'] != files(teacher, prior, snapshot):
        raise ValueError('上轮教师权重、材料或源码变更')
    data, dev, cal = corpus(lib)
    old = previous(prior)
    save_file({'x': old[1].contiguous()}, str(root / 'support.safetensors'))
    rows = [r for r, _ in data] + dev
    pack = tokenize(prior, 'base', [r.text for r in rows])
    if max(map(len, pack['ids'])) > 160:
        raise ValueError('词元过长')
    spec = lock['spec']
    pack.update(labels=LABELS, n=len(data), y=[r.label for r in rows],
                lang=[lib.LANGS.index(r.lang) for r in rows], source=[k for _, k in data],
                teacher={'weights': spec['selection']['best']['weights'],
                         'temperature': spec['temperatures']})
    lib.save(root / 'tokens.json', pack)
    sources = {'tokens.json': root / 'tokens.json', 'support.safetensors': root / 'support.safetensors',
               'tuned.safetensors': prior / 'heads/tuned.safetensors',
               'top.safetensors': prior / 'run-base/top.safetensors',
               'ms_encoder.py': HERE.parent / 'modelscope/ms_encoder.py',
               'student.py': HERE / 'student.py', 'distill_gpu.py': HERE / 'distill_gpu.py'}
    for route in ['broaden', 'retain']:
        for name in [f'{route}/delta.safetensors', f'{route}/cache.safetensors', f'heads/{route}.safetensors']:
            sources[name] = teacher / name
    lib.save(root / 'manifest.json', {k: digest(v) for k, v in sources.items()})
    counts = dict(train=len(data), development=len(dev), calibration=len(cal), source=Counter(pack['source']),
                  teacher=digest(teacher / 'lock.json'))
    lib.save(root / 'counts.json', counts)
    print(counts, flush=True)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for key in ['root', 'teacher', 'prior', 'snapshot']:
        p.add_argument(key, type=Path)
    args = p.parse_args()
    lib = prepare(args.snapshot)
    verify(lib.external(args.root), args.teacher, args.prior, args.snapshot, lib)
