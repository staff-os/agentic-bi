"""盲测任务中预测命令只读题面。所有批次完成封存后才能打开金标。"""
import argparse
from pathlib import Path
import time

import torch

from pack import corpus, prepare
from model import classify_student, identity, lock, reference, restore, support
from screen import LANGS
from student import digest, evaluate, LABELS, read, STUDENTS, tensors
from ms_encoder import tokenize


def filter_rows(lib, ids, items, previous):
    from experiment import overlaps
    base = overlaps(lib, ids, items, previous)
    train, dev, cal = corpus(lib)
    seen = {lib.key(r.text) for r in [x for x, _ in train] + dev + cal}
    base['used'] = list(set(base['used']) | {k for k, r in zip(ids, items) if lib.key(r.text) in seen})
    base['used'].sort()
    return base


def configs(path):
    items = read(path)
    if not items or len({c['name'] for c in items}) != len(items):
        raise ValueError('批次配置缺失或重复')
    for item in items:
        name = item['name']
        if not name.isascii() or not name.isalnum():
            raise ValueError('批次名只能是字母数字组合')
    return items


def teacher_answer(folder, ids, source):
    meta = read(folder / 'sealed.json')
    if (meta['inputs'] != digest(source) or meta['predictions'] != digest(folder / 'predictions.json')
            or meta['lock'] != digest(folder.parent / 'lock.json')):
        raise ValueError('教师题面或预测摘要变化')
    data = read(folder / 'predictions.json')
    if list(data) != ids:
        raise ValueError('教师预测顺序不匹配')
    return [data[i]['guarded'] for i in ids]


def predict(root, teacher, prior, snapshot, lib, batches):
    from corpus import blind
    from evaluate import record
    state = read(root / 'locked.json')
    if identity(root, teacher, prior, snapshot) != state['identity']:
        raise ValueError('锁定的模型、材料或者代码变化')
    if digest(root / 'teacher/lock.json') != digest(teacher / 'lock.json'):
        raise ValueError('教师配置不一致')
    proof, samples = [], []
    predictions = {'teacher': []}
    for cfg in batches:
        folder = root / cfg['name']
        folder.mkdir()
        source = lib.external(cfg['inputs'])
        previous = [lib.external(p) for p in cfg['previous']]
        ids, items = blind(source)
        path = (root / 'teacher' if cfg['name'] == 'fresh' else teacher) / cfg['teacher_name']
        predictions['teacher'].extend(teacher_answer(path, ids, source))
        check = dict(inputs=digest(source), previous=[digest(p) for p in previous],
                     overlaps=filter_rows(lib, ids, items, previous), lock=digest(root / 'locked.json'))
        proof.append((folder, ids, check))
        samples.extend(items)
    start = time.monotonic()
    inputs = tensors(tokenize(prior, 'base', [r.text for r in samples]), 'cpu')
    languages = torch.tensor([LANGS.index(r.lang) for r in samples])
    for name in STUDENTS:
        model = restore(root, prior, name)
        x = evaluate(model, inputs)
        predictions[name] = record(*classify_student(
            x, languages, state['candidates'][name], support(root, name)))
        del model, x
        print(name, len(samples), '累计秒', round(time.monotonic() - start, 2), flush=True)
    offset = 0
    for folder, ids, check in proof:
        result = {i: {k: v[offset + j] for k, v in predictions.items()} for j, i in enumerate(ids)}
        lib.save(folder / 'predictions.json', result)
        check['predictions'] = digest(folder / 'predictions.json')
        lib.save(folder / 'sealed.json', check)
        offset += len(ids)
        print(folder.name, len(ids), '重复', len(set(sum(check['overlaps'].values(), []))), flush=True)


def summarize(keys, gold, rows, method, macro):
    from evaluate import summary
    pairs = [(gold[i], rows[i][method]) for i in keys]
    report = summary(pairs, macro)
    report['accepted_high_wrong'] = sum(label != row[0] and row[1] >= .90 and row[3]
                                        for label, row in pairs)
    for base in ('teacher', 'direct9'):
        was = [gold[i] == rows[i][base][0] for i in keys]
        gain = sum(not ok and a == b[0] for ok, (a, b) in zip(was, pairs))
        loss = sum(ok and a != b[0] for ok, (a, b) in zip(was, pairs))
        report['vs_' + base] = dict(gain=gain, loss=loss)
    return report


def check_seal(folder, cfg):
    info = read(folder / 'sealed.json')
    if (info['inputs'] != digest(Path(cfg['inputs'])) or
            info['lock'] != digest(folder.parent / 'locked.json') or
            info['previous'] != [digest(Path(p)) for p in cfg['previous']] or
            info['predictions'] != digest(folder / 'predictions.json')):
        raise ValueError('已经封存的文件发生变化')


def score(root, lib, batches):
    from corpus import blind, rows
    from experiment import validate
    for cfg in batches:
        check_seal(root / cfg['name'], cfg)
    choice = read(root / 'locked.json')['chosen']
    for cfg in batches:
        folder = root / cfg['name']
        ids, items = blind(cfg['inputs'])
        data = read(folder / 'predictions.json')
        if list(data) != ids:
            raise ValueError('题号不完整')
        labels = lib.external(cfg['gold'])
        gold = {i: LABELS.index(v) for i, v in validate(ids, list(rows(labels, 2))).items()}
        report = {'primary': choice, 'labels': LABELS, 'gold': digest(labels)}
        subsets = {'all': ids}
        for lang in LANGS:
            subsets[lang] = [i for i, r in zip(ids, items) if r.lang == lang]
        for kind in ('domains', 'facets'):
            if cfg.get(kind):
                path = lib.external(cfg[kind])
                report[kind] = digest(path)
                for i, v in validate(ids, list(rows(path, 2))).items():
                    subsets.setdefault(kind + '/' + v, []).append(i)
        excluded = set(sum(read(folder / 'sealed.json')['overlaps'].values(), []))
        for subset in ('full', 'fresh'):
            result = {}
            for method in ('teacher', *STUDENTS):
                groups = {}
                for k, batch_ids in subsets.items():
                    keep = [i for i in batch_ids if subset == 'full' or i not in excluded]
                    if keep:
                        groups[k] = summarize(keep, gold, data, method, not k.startswith('facets/'))
                result[method] = groups
                print(folder.name, subset, method, [round(groups[k]['macro_f1'], 5) for k in (*LANGS, 'all')],
                      groups['all']['accepted'], groups['all']['accepted_wrong'], groups['all']['accepted_risk'])
            report[subset] = result
        lib.save(folder / 'report.json', report)


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('action', choices=['reference', 'lock', 'predict', 'score'])
    for key in ['root', 'teacher', 'prior', 'snapshot']:
        ap.add_argument(key, type=Path)
    ap.add_argument('--threads', type=int, default=5)
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    lib = prepare(args.snapshot)
    root = lib.external(args.root)
    if args.action == 'reference':
        reference(root, args.teacher, args.prior, args.snapshot, lib)
    elif args.action == 'lock':
        lock(root, args.teacher, args.prior, args.snapshot, lib)
    else:
        batches = configs(root / 'batches.json')
        if args.action == 'predict':
            predict(root, args.teacher, args.prior, args.snapshot, lib, batches)
        else:
            score(root, lib, batches)
