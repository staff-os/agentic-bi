"""在仓库外校准、封存、评分。评分之前的步骤均不接收盲测答案。"""
import argparse
from collections import Counter
import json
import math
import statistics

from corpus import (HERE, LABELS, LANGS, SOURCES, augmented, blind, digest, external, fingerprint, key,
                    legacy, rows, save, splits, styled)

NEURAL = tuple(f'{name}/{kind}' for name in ('e5', 'xlmr')
               for kind in ('probe', 'tuned', 'contrast', 'style'))
BASELINES = ('current', 'matched', 'extra', 'style')
SYSTEMS = BASELINES + NEURAL + ('mean',)


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def softmax(logits, temperature):
    if len(logits) != len(LABELS) or not all(math.isfinite(x) for x in logits):
        raise ValueError('分数向量无效')
    values = [math.exp((x - max(logits)) / temperature) for x in logits]
    return [p / sum(values) for p in values]


def decode(prob):
    first, second = sorted(prob, reverse=True)[:2]
    return prob.index(first), first, first - second


def thresholds(probs, items):
    if len(probs) != len(items):
        raise ValueError('校准集与分数数量不一致')
    out = {}
    for lang in LANGS:
        data = [(*decode(p), r.label) for p, r in zip(probs, items) if r.lang == lang]
        best = (0, 1., 1.)
        # 沿用阶段 2 双阈值与最小样本要求，拒判不能排除在 F1 之外。
        for score in (.55, .65, .75, .85, .9, .95, .98):
            for gap in (.25, .4, .55, .7, .85):
                accepted = [y == target for y, s, d, target in data if s > score and d > gap]
                if all(accepted) and len(accepted) >= 12 and len(accepted) > best[0]:
                    best = len(accepted), score, gap
        out[lang] = list(best[1:])
    return out


def matched(root, variant):
    train, dev, cal = {'matched': splits, 'extra': augmented, 'style': styled}[variant]()
    weights = legacy.train([(r.lang.upper(), r.label, r.text) for r in train])
    probs = [legacy.predict(legacy.encode(r.text, weights)) for r in cal]
    limits = thresholds(probs, cal)
    lines = ['nlu-intent/v1\tbi-intent-1', '\t'.join(LABELS)]
    for lang in LANGS:
        lines.append('\t'.join([lang.upper(), *map(str, limits[lang])]))
    for term, (idf, row) in weights.items():
        lines.append('\t'.join([term, *(f'{v:.12g}' for v in [idf] + row)]))
    with (root / (variant + '.tsv')).open('xb') as out:
        out.write(('\n'.join(lines) + '\n').encode())
    save(root / (variant + '.json'), {'limits': limits, 'train': fingerprint(train),
                                 'dev': fingerprint(dev), 'calibration': fingerprint(cal)})


def combine(table):
    # 事先约定的补充对照，两个微调模型等权平均，无额外训练和按语言挑选。
    return [[(a + b) / 2 for a, b in zip(left, right, strict=True)]
            for left, right in zip(table['e5/tuned'], table['xlmr/tuned'], strict=True)]


def calibrate(root):
    train, dev, cal = splits()
    spec = {}
    matrix = {}
    dev_f1 = {}
    for variant, data in [('matched', train), ('extra', augmented()[0]), ('style', styled()[0])]:
        if read(root / (variant + '.json'))['train'] != fingerprint(data):
            raise ValueError('小模型训练材料与候选不一致')
    for system in NEURAL:
        name, kind = system.split('/')
        extra = kind in ('contrast', 'style')
        summary = read(root / name / (kind + '.json' if extra else 'training.json'))
        dev_f1[system] = (summary['f1'] if extra else
                          summary[kind]['history'][summary[kind]['epoch'] - 1]['f1'])
        fit_data = {'contrast': augmented, 'style': styled}.get(kind, splits)()[0]
        for field, data in [('train', fit_data), ('dev', dev), ('calibration', cal)]:
            if summary[field] != fingerprint(data):
                raise ValueError(f'{system} 的 {field} 材料不一致')
        scores = read(root / (system + '-cal.json'))

        def loss(t):
            return -sum(math.log(max(1e-12, softmax(vector, t)[item.label]))
                        for vector, item in zip(scores, cal, strict=True))

        temperature = min((.5, .7, .85, 1., 1.25, 1.5, 2., 2.5, 3.), key=loss)
        matrix[system] = [softmax(x, temperature) for x in scores]
        spec[system] = {'temperature': temperature, 'limits': thresholds(matrix[system], cal)}
    spec['mean'] = {'limits': thresholds(combine(matrix), cal)}
    weights = [s + '.tsv' for s in BASELINES] + [s + '.safetensors' for s in NEURAL]
    for path in sorted((root / 'models').glob('*/*')):
        if path.is_file():
            weights.append(path.relative_to(root).as_posix())
    chosen = max(dev_f1, key=lambda s: (min(dev_f1[s]), sum(dev_f1[s])))
    save(root / 'lock.json', {'models': spec, 'selected_on_dev': chosen, 'dev_f1': dev_f1,
                              'sha256': {f: digest(root / f) for f in weights},
                              'sources': {str(p.relative_to(HERE.parent)): digest(p) for p in
                                          [*SOURCES, HERE / 'contrast.tsv', HERE / 'style.txt',
                                           HERE.parent / 'train.py', HERE.parent / 'Predict.java',
                                           *sorted(HERE.glob('*.py'))]}})


def check_lock(root):
    lock = read(root / 'lock.json')
    for folder, section in [(root, 'sha256'), (HERE.parent, 'sources')]:
        for path, expected in lock[section].items():
            if digest(folder / path) != expected:
                raise ValueError(f'封存后文件变化 {path}')
    return lock


def prepare(root, inputs):
    check_lock(root)
    ids, items = blind(inputs)
    seen = {key(x.text) for group in styled() for x in group}
    seen.update(key(text) for _, _, text in legacy.expand())
    overlap = [i for i, r in zip(ids, items) if key(r.text) in seen]
    if len({key(r.text) for r in items}) != len(ids):
        raise ValueError('盲评输入自身有重复')
    # 保留原始全量分母。额外列出与历史训练有完全相同句子的 ID，另报去重后结果。
    save(root / 'inputs.json', dict(sha256=digest(inputs), ids=ids, overlap=overlap))
    with (root / 'for-java.tsv').open('x', encoding='utf-8', newline='\n') as out:
        for ident, r in zip(ids, items):
            out.write(f'{r.lang}\t{ident}\t{r.text}\n')


def seal(root, inputs):
    spec = check_lock(root)['models']
    ids, items = blind(inputs)
    if read(root / 'inputs.json')['sha256'] != digest(inputs):
        raise ValueError('盲评输入变动')
    predictions = {}
    for name in BASELINES:
        java = rows(root / (name + '-java.tsv'), 4)
        predictions[name] = {}
        for ident, (intent, score, gap, flag) in zip(ids, java, strict=True):
            if intent not in LABELS or not 0 <= float(gap) <= float(score) <= 1 or flag not in ('true', 'false'):
                raise ValueError('Java 输出无效')
            predictions[name][ident] = (LABELS.index(intent), flag == 'true')
    matrix = {}
    for name in NEURAL:
        data = read(root / (name + '-blind.json'))
        if list(data) != ids:
            raise ValueError(f'{name} 编号不一致')
        matrix[name] = [softmax(data[i], spec[name]['temperature']) for i in ids]
    matrix['mean'] = combine(matrix)
    for name, probs in matrix.items():
        predictions[name] = {}
        for ident, item, prob in zip(ids, items, probs, strict=True):
            y, confidence, gap = decode(prob)
            minimum, margin = spec[name]['limits'][item.lang]
            predictions[name][ident] = (y, confidence > minimum and gap > margin)
    save(root / 'predictions.json', predictions)
    save(root / 'sealed.json', {f: digest(root / f) for f in
                                ('lock.json', 'inputs.json', 'predictions.json')})


def measure(triples):
    if not triples:
        raise ValueError('空分组')
    matrix = [[0] * len(LABELS) for _ in LABELS]
    accepted = correct = accepted_correct = dangerous = 0
    actions = {LABELS.index(i) for i in ['QUERY', 'REPORT', 'ANALYSIS']}
    for y, pred, keep in triples:
        matrix[y][pred] += 1
        correct += y == pred
        accepted += keep
        accepted_correct += keep and y == pred
        dangerous += keep and y not in actions and pred in actions
    f1 = {}
    for i, label in enumerate(LABELS):
        support = sum(matrix[i])
        if not support:
            raise ValueError('缺少实际类别 ' + label)
        f1[label] = 2 * matrix[i][i] / (support + sum(row[i] for row in matrix))
    return dict(n=len(triples), correct=correct, accuracy=correct / len(triples),
                macro_f1=statistics.mean(f1.values()), per_class=f1, matrix=matrix,
                accepted=accepted, accepted_correct=accepted_correct,
                rejected=len(triples) - accepted, accepted_action_risk=dangerous)


def score(root, inputs, gold):
    check_lock(root)
    for path, value in read(root / 'sealed.json').items():
        if value != digest(root / path):
            raise ValueError('预测封存后文件变化')
    ids, items = blind(inputs)
    manifest = read(root / 'inputs.json')
    predictions = read(root / 'predictions.json')
    pairs = list(rows(external(gold), 2))
    labels = {i: LABELS.index(y) for i, y in pairs}
    if len(labels) != len(pairs) or set(labels) != set(ids) or digest(inputs) != manifest['sha256']:
        raise ValueError('题号或文件不匹配')
    report = {'labels': LABELS, 'gold': digest(gold), 'overlap': manifest['overlap']}
    for group in ['all', 'unseen']:
        result = {}
        for system in SYSTEMS:
            by_lang = {}
            for lang in [*LANGS, 'all']:
                keys = [i for i, item in zip(ids, items) if (lang == 'all' or item.lang == lang)
                        and (group == 'all' or i not in manifest['overlap'])]
                values = [(labels[i], *predictions[system][i]) for i in keys]
                stats = measure(values)
                stats['paired'] = dict(Counter(
                    ('same' if (pred == y) == (predictions['current'][i][0] == y)
                     else 'gain' if pred == y else 'loss') for i, (y, pred, _) in zip(keys, values)))
                by_lang[lang] = stats
            result[system] = by_lang
            print(group, system, *(round(s['macro_f1'], 4) for s in by_lang.values()),
                  'accepted', by_lang['all']['accepted'], 'risks', by_lang['all']['accepted_action_risk'])
        report[group] = result
    save(root / 'results.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['matched', 'extra', 'style', 'calibrate', 'prepare', 'seal', 'score'])
    parser.add_argument('root', type=external)
    parser.add_argument('--inputs', type=external)
    parser.add_argument('--gold', type=external)
    args = parser.parse_args()
    if args.action == 'score':
        score(args.root, args.inputs, args.gold)
    elif args.action in ['prepare', 'seal']:
        (prepare if args.action == 'prepare' else seal)(args.root, args.inputs)
    else:
        if args.action == 'calibrate':
            calibrate(args.root)
        else:
            matched(args.root, args.action)
