"""分离开发、封存和评分。独立答案只在最后一个步骤读取。"""
import argparse
from collections import Counter

import torch

from materials import HERE, LABELS, LANGS, digest, external, key, partitions, save
from corpus import blind, legacy, rows
from candidate import OLD, VIEWS, baseline, encode, features, fit, predict_views, read, targets
from policy import accepted, confidence, metrics

SYSTEMS = (*OLD, *VIEWS, 'fusion', 'guarded')


def identity(root, base):
    train = root / 'models22'
    baseline_dir = root / 'baseline'
    files = [root / 'fit.json', root / 'data.json',
             *train.glob('*.safetensors'), *train.glob('*.json'),
             *baseline_dir.glob('*.safetensors'), *baseline_dir.glob('*.json'),
             *(root / 'heads').glob('*.safetensors')]
    code = [*HERE.glob('*.py'), *HERE.glob('*.tsv'), HERE / 'pairs.txt', HERE.parent / 'train.py',
            *[p for p in (HERE.parent / 'experiments').glob('*') if p.suffix in ('.tsv', '.txt', '.py')],
            HERE.parent / 'training.txt', HERE.parent / 'calibration.txt']
    return dict(files={p.relative_to(root).as_posix(): digest(p) for p in sorted(files)},
                code={p.relative_to(HERE.parent).as_posix(): digest(p) for p in sorted(code)},
                base={p.name: digest(p) for p in base.iterdir() if p.is_file()})


def lock(root, base):
    data, dev, cal = partitions()
    training = [x for x, _ in data]
    pack = read(root / 'fit.json')
    sha = digest(root / 'fit.json')
    if (pack['y'] != [x.label for x in training + dev] or
            pack['lang'] != [LANGS.index(x.lang) for x in training + dev] or
            pack['n'] != len(data) or read(root / 'data.json')['sha256'] != sha):
        raise ValueError('开发及训练数据与训练包不一致')
    for tag in ('plain', 'paired'):
        info = read(root / 'models22' / (tag + '.json'))
        if info['train_sha256'] != sha or info['sha256'] != digest(root / 'models22' / (tag + '.safetensors')):
            raise ValueError('模型版本或训练样本版本错误')
    cache = features(root)
    # 复核原始词元和跨设备推理，不用盲题检查接线。
    from transformers import AutoTokenizer
    tokenizer = AutoTokenizer.from_pretrained(base, local_files_only=True)
    if pack['ids'] != tokenizer(['query: ' + x.text for x in training + dev],
                                 truncation=False)['input_ids']:
        raise ValueError('词元版本或原问次序不匹配')
    combined = encode(root, base, [r.text for r in dev + cal])
    parity = {}
    for k, values in combined.items():
        expected = cache[k][len(data):]
        actual = values[:len(dev)]
        similarity = torch.nn.functional.cosine_similarity(expected[:, :384], actual[:, :384])
        if float(similarity.min()) < .999:
            raise ValueError('开发样本跨设备表示不一致')
        parity[k] = {'min_cos': similarity.min().item()}
        if k != 'base':
            same = actual[:, 384:392].argmax(1) == expected[:, 384:392].argmax(1)
            parity[k]['same'] = int(same.sum())
            if not same.all():
                raise ValueError('开发样本跨设备标签不一致')
    spec = fit(root, len(data), targets(training)[0], dev, cal,
               {k: v[len(dev):] for k, v in combined.items()}, cache)
    save(root / 'locked.json', dict(schema='bi-e5-intent/2.2', main='guarded',
                                    controls=list(SYSTEMS), spec=spec, parity=parity,
                                    identity=identity(root, base)))
    print('dev', spec['view_dev'], 'fusion', spec['fusion']['weights'], spec['fusion']['dev'])
    print('calibration', spec['limits']['guarded'], 'parity', parity)


def overlap(ids, items, previous):
    data, dev, cal = partitions()
    known = {key(x.text) for x in [x for x, _ in data] + dev + cal}
    known.update(key(t) for _, _, t in legacy.expand())
    history = set()
    for path in previous:
        history.update(key(text) for _, _, text in rows(path, 3))
    group = {'train_or_dev': [], 'earlier': []}
    seen = set()
    for i, r in zip(ids, items, strict=True):
        k = key(r.text)
        if k in seen:
            raise ValueError('盲题内重复')
        seen.add(k)
        if k in known:
            group['train_or_dev'].append(i)
        if k in history:
            group['earlier'].append(i)
    return group


def record(prob, keep):
    high, gap = confidence(prob)
    if not (torch.isfinite(prob).all() and (prob >= 0).all() and
            torch.allclose(prob.sum(1), torch.ones_like(high), atol=1e-5)):
        raise ValueError('意图预测无效')
    return list(zip(prob.argmax(1).tolist(), high.tolist(), gap.tolist(), keep.tolist(), strict=True))


def predict(root, base, inputs, previous):
    lockfile = root / 'locked.json'
    manifest = read(lockfile)
    if identity(root, base) != manifest['identity']:
        raise ValueError('封存后文件变化')
    ids, items = blind(inputs)
    duplicates = overlap(ids, items, previous)
    spec = manifest['spec']
    languages = targets(items)[1]
    values = encode(root, base, [r.text for r in items])
    n = read(root / 'data.json')['training']
    train = {k: v[:n] for k, v in features(root).items()}
    table, merged, safe, votes = predict_views(root, train, values, spec)
    systems = {}
    for name in OLD:
        systems[name] = record(*baseline(root / 'baseline', values, name, languages))
    for name, prob in {**table, 'fusion': merged, 'guarded': merged}.items():
        decision = safe if name == 'guarded' else torch.ones_like(safe)
        keep = accepted(prob, languages, spec['limits'][name], decision)
        systems[name] = record(prob, keep)
    predictions = {i: {k: systems[k][j] for k in SYSTEMS} for j, i in enumerate(ids)}
    save(root / 'predictions.json', predictions)
    save(root / 'sealed.json', dict(inputs=digest(inputs), weights=digest(lockfile),
                                    predictions=digest(root / 'predictions.json'),
                                    overlaps=duplicates, previous=[digest(p) for p in previous],
                                    votes=dict(Counter(votes.tolist()))))
    print('sealed', len(ids), 'overlap', {k: len(v) for k, v in duplicates.items()})


def summary(rows_in, include_f1):
    actual = torch.tensor([x[0] for x in rows_in])
    pred = torch.tensor([x[1][0] for x in rows_in])
    high = torch.tensor([x[1][1] for x in rows_in])
    passed = torch.tensor([x[1][3] for x in rows_in])
    correct = actual == pred
    risk = (actual < 5) & (pred >= 5)
    n = len(actual)
    # 固定覆盖率只用于诊断排序质量，不能替代正式阈值。
    fixed = high.argsort(descending=True, stable=True)[:int(.7 * n)]
    out = dict(n=n, correct=int(correct.sum()), accepted=int(passed.sum()),
               accepted_wrong=int((~correct & passed).sum()), action_risk=int(risk.sum()),
               accepted_risk=int((passed & risk).sum()), high=int((high >= .9).sum()),
               high_wrong=int((~correct & (high >= .9)).sum()),
               fixed_n=len(fixed), fixed_wrong=int((~correct[fixed]).sum()))
    if include_f1:
        out['macro_f1'], out['f1'], out['matrix'] = metrics(actual, pred)
    return out


def score(root, inputs, gold, facets):
    proof = read(root / 'sealed.json')
    if (digest(inputs) != proof['inputs'] or digest(root / 'predictions.json') != proof['predictions']
            or digest(root / 'locked.json') != proof['weights']):
        raise ValueError('封存后输入、模型配置或预测被修改')
    ids, items = blind(inputs)
    truth = list(rows(gold, 2))
    annotations = list(rows(facets, 2))
    categories = dict(annotations)
    answers = {i: LABELS.index(label) for i, label in truth}
    predictions = read(root / 'predictions.json')
    if (set(ids) != set(answers) or set(ids) != set(categories) or list(predictions) != ids
            or len(annotations) != len(ids) or len(truth) != len(ids)):
        raise ValueError('题号有缺失或重复')
    report = dict(gold=digest(gold), facets=digest(facets), labels=LABELS)
    excluded = set(sum(proof['overlaps'].values(), []))
    for scope in ['full', 'fresh']:
        result = {}
        for name in SYSTEMS:
            def collect(part):
                index = [i for i, x in zip(ids, items)
                         if (scope == 'full' or i not in excluded)
                         and part in ('all', x.lang, categories[i])]
                pairs = [(answers[i], predictions[i][name]) for i in index]
                stats = summary(pairs, part in (*LANGS, 'all'))
                stats['paired'] = dict(Counter(
                    'same' if (answers[i] == predictions[i][name][0]) == (answers[i] == predictions[i]['style'][0])
                    else 'gain' if answers[i] == predictions[i][name][0] else 'loss' for i in index))
                return stats
            result[name] = {k: collect(k) for k in [*LANGS, 'all', *sorted(set(categories.values()))]}
            print(scope, name, [round(result[name][k]['macro_f1'], 4) for k in (*LANGS, 'all')],
                  result[name]['all']['accepted'], result[name]['all']['accepted_wrong'],
                  result[name]['all']['accepted_risk'])
        report[scope] = result
    save(root / 'report.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['lock', 'predict', 'score'])
    parser.add_argument('root', type=external)
    parser.add_argument('--base', type=external)
    parser.add_argument('--inputs', type=external)
    parser.add_argument('--previous', type=external, nargs='*', default=[])
    parser.add_argument('--gold', type=external)
    parser.add_argument('--facets', type=external)
    parser.add_argument('--threads', type=int, default=4)
    args = parser.parse_args()
    torch.set_num_threads(args.threads)
    if args.action == 'lock':
        lock(args.root, args.base)
    elif args.action == 'predict':
        predict(args.root, args.base, args.inputs, args.previous)
    else:
        score(args.root, args.inputs, args.gold, args.facets)
