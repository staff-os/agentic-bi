"""第二次独立检查。固定首轮分类器，只允许降低其接纳范围。"""
import argparse
from pathlib import Path

import torch

from risk import fit, calibrate, check
from prepare import HERE
from pack import prepare, corpus
from model import read, digest, identity, restore, support, evaluate, classify_student
from ms_encoder import tensors, tokenize, LABELS
from transfer_model import cpu_features, classify
from run import filter_rows
from experiment import validate


def versions(root):
    folder = root / 'review'
    return {f.name: digest(f) for f in [root / 'locked.json', root / 'batches.json',
            folder / 'development.json', folder / 'lexical.json', *HERE.glob('*.py')]}


def lock(root, lib):
    folder = root / 'review'
    _, dev, cal = corpus(lib)
    data = read(folder / 'development.json')
    weights = read(folder / 'lexical.json')
    logistic = fit(dev, data['dev'], weights)
    rules = calibrate(cal, data['calibration'], weights, logistic)
    settings = dict(logistic=logistic, rules=rules, variant='distill12', versions=versions(root))
    lib.save(folder / 'policy.json', settings)
    print(settings, flush=True)


def predict(root, teacher, prior, snapshot, cfg, lib):
    from corpus import blind, save
    from candidate import targets
    from evaluate import record
    folder = root / 'review'
    settings = read(folder / 'policy.json')
    weights = read(folder / 'lexical.json')
    if settings['versions'] != versions(root):
        raise ValueError('校准输入变更')
    state = read(root / 'locked.json')
    if state['identity'] != identity(root, teacher, prior, snapshot):
        raise ValueError('冻结资产变更')
    inputs = lib.external(cfg['inputs'])
    ids, samples = blind(inputs)
    history = [lib.external(f) for f in cfg['previous']]
    overlaps = filter_rows(lib, ids, samples, history)
    lang = targets(samples)[1]
    features = cpu_features(teacher, prior, samples)
    old = classify(teacher, prior, features, lang, read(teacher / 'lock.json')['spec'])['guarded']
    inputs_cpu = tensors(tokenize(prior, 'base', [r.text for r in samples]), 'cpu')
    table = {'teacher': old}
    for name in ['distill9', 'distill12']:
        outputs = evaluate(restore(root, prior, name), inputs_cpu)
        table[name] = record(*classify_student(outputs, lang, state['candidates'][name], support(root, name)))
    rows = {i: {k: v[pos] for k, v in table.items()} for pos, i in enumerate(ids)}
    decisions = apply(rows, ids, samples, weights, settings)
    save(folder / 'predictions.json', decisions)
    save(folder / 'sealed.json', dict(inputs=digest(inputs), policy=digest(folder / 'policy.json'),
                                     predictions=digest(folder / 'predictions.json'), overlaps=overlaps))


def apply(rows, ids, items, weights, settings):
    for i, row in zip(ids, items, strict=True):
        raw = rows[i][settings['variant']]
        reliability, accepted = check(row.text, row.lang, raw, weights, settings)
        rows[i]['review'] = [*raw[:3], accepted]
        rows[i]['reliability'] = reliability
    return rows


def grade(root, cfg, lib):
    from corpus import blind, rows, save
    from evaluate import summary
    folder = root / 'review'
    seal = read(folder / 'sealed.json')
    if (seal['predictions'] != digest(folder / 'predictions.json') or seal['inputs'] != digest(Path(cfg['inputs']))
            or seal['policy'] != digest(folder / 'policy.json')):
        raise ValueError('第二次预测封存不一致')
    weights, settings = read(folder / 'lexical.json'), read(folder / 'policy.json')
    result = {}
    for batch in [cfg] + read(root / 'batches.json'):
        name = batch['name']
        where = folder if name == cfg['name'] else root / name
        proof = read(where / 'sealed.json')
        if digest(where / 'predictions.json') != proof['predictions'] or digest(Path(batch['inputs'])) != proof['inputs']:
            raise ValueError('题面或预测摘要不一致')
        ids, items = blind(batch['inputs'])
        data = read(where / 'predictions.json')
        if name != cfg['name']:
            data = apply(data, ids, items, weights, settings)
        truth = {i: LABELS.index(x) for i, x in validate(ids, list(rows(Path(batch['gold']), 2))).items()}
        excluded = set(sum(proof['overlaps'].values(), []))
        groups = {'all': ids}
        for i, item in zip(ids, items):
            groups.setdefault(item.lang, []).append(i)
        for k in ['domains', 'facets']:
            if k in batch:
                for i, v in validate(ids, list(rows(Path(batch[k]), 2))).items():
                    groups.setdefault(k + '/' + v, []).append(i)
        output = {}
        for mode in ('full', 'fresh'):
            output[mode] = {}
            for variant in ('teacher', 'distill9', 'distill12', 'review'):
                stats = {}
                for g, index in groups.items():
                    kept = [i for i in index if mode == 'full' or i not in excluded]
                    if not kept:
                        continue
                    pairs = [(truth[i], data[i][variant]) for i in kept]
                    stat = summary(pairs, not g.startswith('facets/'))
                    stat['accepted_high_wrong'] = sum(
                        label != row[0] and row[1] >= .90 and row[3] for label,row in pairs)
                    old = [truth[i] == data[i]['teacher'][0] for i in kept]
                    stat['vs_teacher'] = dict(
                        gain=sum(not ok and y == row[0] for ok, (y, row) in zip(old, pairs)),
                        loss=sum(ok and y != row[0] for ok, (y, row) in zip(old, pairs)))
                    stats[g] = stat
                output[mode][variant] = stats
        result[name] = output
        for variant, values in output['fresh'].items():
            x = values['all']
            print(name, variant, [round(values[k]['macro_f1'], 5) for k in ['zh', 'en', 'mixed', 'all']],
                  x['n'], x['correct'], x['accepted'], x['accepted_wrong'], x['accepted_risk'],
                  x['accepted_high_wrong'])
    save(folder / 'grades.json', result)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('stage', choices=['lock', 'predict', 'grade'])
    for key in ('root', 'teacher', 'prior', 'snapshot'):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    lib = prepare(args.snapshot)
    root = lib.external(args.root)
    torch.set_num_threads(4)
    if args.stage == 'lock':
        lock(root, lib)
    elif args.stage == 'predict':
        predict(root, args.teacher, args.prior, args.snapshot, read(root / 'second.json'), lib)
    else:
        grade(root, read(root / 'second.json'), lib)
