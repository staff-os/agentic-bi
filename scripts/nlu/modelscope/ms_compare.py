"""锁定 ModelScope 候选，成对比较换底座、训练和引入公开数据的影响。"""
import argparse
import json
from pathlib import Path

import torch
from safetensors.torch import load_file, save_file

from ms_encoder import HASHES, LABELS, NAMES, digest
from ms_materials import FILE, GRETEL, prepare

MODELS = ('base', 'tuned', 'qwen')
WEIGHTS = [(1, 0, 0), (0, 1, 0), (0, 0, 1),
           (0, .5, .5), (.25, .5, .25), (.25, .25, .5)]


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def vectors(root, phase):
    base = load_file(str(root / ('run-base/features.safetensors' if phase == 'train'
                                 else phase + '-base.safetensors')))
    qwen = load_file(str(root / ('run-qwen/features.safetensors' if phase == 'train'
                                 else phase + '-qwen.safetensors')))
    result = {'base': base['frozen'], 'tuned': base['tuned'], 'qwen': qwen['frozen']}
    if any(not torch.isfinite(v).all() for v in result.values()):
        raise ValueError('无效表示')
    return result


def fold(full, n, dev_count, public):
    # 训练特征按 BI 训练、开发、公开训练的顺序保存，开发行不能参加核矩阵拟合。
    return torch.cat([full[:n], full[n + dev_count:]]) if public else full[:n]


def normalize(x, center):
    return torch.nn.functional.normalize(x - center, dim=1)


def gram(z, x):
    return ((1 + z @ x.T) / 2).pow(3)


def fit(head, x, y, dev, cal):
    center = x.mean(0)
    x = normalize(x, center)
    mat = gram(x, x)
    penalty = torch.bincount(y)[y].float()
    mat.diagonal().add_(.3 * penalty / penalty.mean())
    # 只从训练数据确定中心和类别惩罚。所有消融共用上一阶段的三次核及正则系数。
    weights = torch.cholesky_solve(torch.nn.functional.one_hot(y, 8).float(), torch.linalg.cholesky(mat))
    save_file({'center': center, 'alpha': weights.contiguous()}, str(head))
    return [gram(normalize(v, center), x) @ weights * 10 for v in [dev, cal]]


def mix(scores, weights):
    return sum(scores[k] * w for k, w in zip(MODELS, weights, strict=True))


def gate(views, fused):
    # 数据动作要三路同意，其他意图需要至少两路。这个信号只用于拒判。
    pred = fused.argmax(1)
    agree = torch.stack([v.argmax(1) == pred for v in views.values()]).sum(0)
    return agree >= torch.where(pred >= 5, 3, 2)


def calibrate(p, y, lang, safe):
    from policy import confidence
    high, gap = confidence(p)
    pred = p.argmax(1)
    limits = {}
    for i, name in enumerate(('zh', 'en', 'mixed')):
        best = (0, 1., 1.)
        for peak in [.5, .65, .75, .85, .9, .95, .975, .99]:
            for margin in [.1, .25, .5, .75, .9]:
                keep = safe & (lang == i) & (high > peak) & (gap > margin)
                count = int(keep.sum())
                wrong = int(((pred != y) & keep).sum())
                risks = int(((y < 5) & (pred >= 5) & keep).sum())
                if count >= 20 and not risks and wrong / count <= .02 and count > best[0]:
                    best = count, peak, margin
        limits[name] = best[1:]
    return limits


def identity(root):
    files = [root / 'data.json', root / 'selection.tsv', root / 'control/locked.json',
             root / 'control/sealed.json', *root.glob('run-*/*'), *root.glob('cal-*.safetensors'),
             *root.glob('heads/*.safetensors'), *root.glob('*-tokens.json')]
    for name in NAMES.values():
        files.extend(p for p in (root / name).iterdir() if p.is_file())
    return {'files': {p.relative_to(root).as_posix(): digest(p) for p in files},
            'code': {p.name: digest(p) for p in Path(__file__).parent.glob('*.py')}}


def lock(root, lib):
    from candidate import targets
    from policy import evaluate, rank, temperature
    info = read(root / 'data.json')
    if digest(root / FILE) != GRETEL or info['gretel'] != GRETEL:
        raise ValueError('公开训练分片变更')
    for name in NAMES:
        run = read(root / ('run-' + name) / 'run.json')
        if (run['base'] != HASHES[name] or run['tokens'] != digest(root / (name + '-tokens.json'))
                or run['rows'] != info['n'] + info['dev'] + info['public']):
            raise ValueError('训练来源版本不符')
        for filename, expected in run['files'].items():
            if digest(root / ('run-' + name) / filename) != expected:
                raise ValueError('训练文件被改动')
    train, dev, cal = lib.partitions()
    labels = targets([r for r, _ in train])[0]
    dev_y, dev_lang = targets(dev)
    cal_y, cal_lang = targets(cal)
    n, d = len(train), len(dev)
    full, local = vectors(root, 'train'), vectors(root, 'cal')
    folder = root / 'heads'
    folder.mkdir()
    spec = {}
    for public in (False, True):
        suffix = '_public' if public else ''
        dev_probs, cal_probs = {}, {}
        for name in MODELS:
            k = name + suffix
            x = fold(full[name], n, d, public)
            y = torch.cat([labels, torch.full((info['public'],), LABELS.index('QUERY'))]) if public else labels
            z, c = fit(folder / (k + '.safetensors'), x, y, local[name][:d], local[name][d:])
            temp = temperature(z, dev_y)
            dev_probs[name] = torch.softmax(z / temp, 1)
            cal_probs[name] = torch.softmax(c / temp, 1)
            spec[k] = dict(temp=temp, dev=evaluate(dev_y, dev_lang, z),
                           limits=calibrate(cal_probs[name], cal_y, cal_lang, torch.ones_like(cal_y).bool()))
        for j, w in enumerate(WEIGHTS):
            name = 'vote' + suffix + str(j)
            fused = mix(cal_probs, w)
            spec[name] = dict(weights=w, public=public,
                              dev=evaluate(dev_y, dev_lang, mix(dev_probs, w)),
                              limits=calibrate(fused, cal_y, cal_lang, gate(cal_probs, fused)))
    chosen = max((k for k in spec if k.startswith('vote')), key=lambda k: rank(spec[k]['dev']))
    lib.save(root / 'locked.json', {'spec': spec, 'chosen': chosen, 'identity': identity(root),
                                    'inputs': read(root / 'control/sealed.json')['inputs']})
    print('开发集预选', chosen, spec[chosen], flush=True)


def predict(root, lib, inputs):
    from corpus import blind, rows
    from evaluate import record
    from policy import accepted
    from candidate import targets
    manifest = read(root / 'locked.json')
    if digest(inputs) != manifest['inputs'] or identity(root) != manifest['identity']:
        raise ValueError('候选或题面已改变')
    ids, items = blind(inputs)
    info = read(root / 'data.json')
    languages = targets(items)[1]
    full, queries = vectors(root, 'train'), vectors(root, 'blind')
    result = {}
    for public in (False, True):
        suffix = '_public' if public else ''
        probs = {}
        for name in MODELS:
            k = name + suffix
            spec = manifest['spec'][k]
            head = load_file(str(root / 'heads' / (k + '.safetensors')))
            x = fold(full[name], info['n'], info['dev'], public)
            kernel = gram(normalize(queries[name], head['center']), normalize(x, head['center']))
            prob = (kernel @ head['alpha'] * (10 / spec['temp'])).softmax(1)
            probs[name] = prob
            result[k] = record(prob, accepted(prob, languages, spec['limits'], torch.ones_like(languages).bool()))
        for j in range(len(WEIGHTS)):
            k = 'vote' + suffix + str(j)
            spec = manifest['spec'][k]
            fused = mix(probs, spec['weights'])
            result[k] = record(fused, accepted(fused, languages, spec['limits'], gate(probs, fused)))
    control = read(root / 'control/sealed.json')
    if digest(root / 'control/predictions.json') != control['predictions']:
        raise ValueError('原模型预测摘要失效')
    old = read(root / 'control/predictions.json')
    result['previous'] = [old[i]['guarded'] for i in ids]
    result['chosen'] = result[manifest['chosen']]
    history = set(sum(control['overlaps'].values(), []))
    used = {lib.key(text) for domain, text in rows(root / 'selection.tsv', 2)}
    excluded = [i for i, x in zip(ids, items) if i in history or lib.key(x.text) in used]
    lib.save(root / 'predictions.json', {i: {k: v[j] for k, v in result.items()} for j, i in enumerate(ids)})
    lib.save(root / 'sealed.json', dict(inputs=digest(inputs), predictions=digest(root / 'predictions.json'),
                                        weights=digest(root / 'locked.json'), excluded=excluded))
    print('封存', len(ids), '去重排除', len(excluded))


def score(root, lib, inputs, gold, facets):
    from corpus import blind, rows
    from evaluate import summary
    stamp = read(root / 'sealed.json')
    for file, k in [(inputs, 'inputs'), (root / 'predictions.json', 'predictions'), (root / 'locked.json', 'weights')]:
        if digest(file) != stamp[k]:
            raise ValueError('封存记录已被改变')
    ids, items = blind(inputs)
    predictions = read(root / 'predictions.json')
    answers = list(rows(gold, 2))
    groups = list(rows(facets, 2))
    truth = {i: LABELS.index(v) for i, v in answers}
    labels = dict(groups)
    if (set(ids) != set(truth) or set(ids) != set(labels) or list(predictions) != ids
            or len(ids) != len(answers) or len(ids) != len(groups)):
        raise ValueError('标注或题号不完整')
    out = {'labels': LABELS, 'gold': digest(gold), 'facets': digest(facets)}
    for scope in ('full', 'fresh'):
        scores = {}
        for system in predictions[ids[0]]:
            scores[system] = {}
            for g in ['zh', 'en', 'mixed', 'all', *sorted(set(labels.values()))]:
                keys = [i for i, x in zip(ids, items) if g in ('all', x.lang, labels[i])
                        and (scope == 'full' or i not in stamp['excluded'])]
                pairs = [(truth[i], predictions[i][system]) for i in keys]
                stats = summary(pairs, g in ('zh', 'en', 'mixed', 'all'))
                old = [truth[i] == predictions[i]['previous'][0] for i in keys]
                stats['gain'] = sum(not a and y == x[0] for a, (y, x) in zip(old, pairs))
                stats['loss'] = sum(a and y != x[0] for a, (y, x) in zip(old, pairs))
                scores[system][g] = stats
            print(scope, system, *(round(scores[system][g]['macro_f1'], 4) for g in ['zh', 'en', 'mixed', 'all']))
        out[scope] = scores
    lib.save(root / 'report.json', out)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['lock', 'predict', 'score'])
    parser.add_argument('root', type=Path)
    parser.add_argument('snapshot', type=Path)
    parser.add_argument('--inputs', type=Path)
    parser.add_argument('--gold', type=Path)
    parser.add_argument('--facets', type=Path)
    args = parser.parse_args()
    torch.set_num_threads(4)
    lib = prepare(args.snapshot)
    work = lib.external(args.root)
    if args.action == 'lock':
        lock(work, lib)
    elif args.action == 'predict':
        predict(work, lib, args.inputs)
    else:
        score(work, lib, args.inputs, args.gold, args.facets)
