"""两个已评分实验的配对核对。固定同一套题面、金标和排重分母。"""
import argparse
from pathlib import Path
import json
import sys

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from materials import LABELS, LANGS, digest, external, save
from corpus import blind, rows


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def load(run, inputs, gold):
    proof = read(run / 'sealed.json')
    report = read(run / 'report.json')
    if (proof['inputs'] != digest(inputs) or proof['weights'] != digest(run / 'locked.json')
            or proof['predictions'] != digest(run / 'predictions.json') or report['gold'] != digest(gold)):
        raise ValueError('题面、金标、候选或封存摘要不一致')
    return read(run / 'predictions.json'), set(sum(proof['overlaps'].values(), []))


def macro(y, pred):
    vals = []
    for c in range(len(LABELS)):
        truth = y == c
        guess = pred == c
        n = truth.sum(axis=-1)
        if np.any(n == 0):
            raise ValueError('缺少类别')
        vals.append(2 * (truth & guess).sum(axis=-1) / (n + guess.sum(axis=-1)))
    return np.mean(vals, axis=0)


def summarize(y, items):
    pred, score, _, keep = map(np.array, zip(*items))
    err = pred != y
    risk = (y < 5) & (pred >= 5)
    idx = np.argsort(-score, kind='stable')[:int(len(items) * .7)]
    return dict(f1=float(macro(y, pred)), correct=int(sum(~err)), high=int(sum(score >= .9)),
                high_wrong=int(sum(err & (score >= .9))), accepted=int(sum(keep)),
                wrong=int(sum(err & keep)), risk=int(sum(risk & keep)),
                fixed_n=len(idx), fixed_wrong=int(sum(err[idx])))


def paired(y, langs, left, right):
    # 在语言与标签的每个交叉组内有放回抽样，两个模型使用同一题号序列。
    rng = np.random.default_rng(20261222)
    draws = []
    for lang in sorted(set(langs)):
        for c in range(len(LABELS)):
            ids = np.flatnonzero((langs == lang) & (y == c))
            if len(ids) == 0:
                raise ValueError('配对样本中缺少语言或类别')
            draws.append(rng.choice(ids, size=(2000, len(ids))))
    indices = np.hstack(draws)
    delta = macro(y[indices], right[indices]) - macro(y[indices], left[indices])
    return dict(gain=int(sum((left != y) & (right == y))), loss=int(sum((left == y) & (right != y))),
                f1_delta=float(macro(y, right) - macro(y, left)),
                interval=np.quantile(delta, [.025, .975]).tolist())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ['first', 'second', 'inputs', 'gold', 'output']:
        parser.add_argument(name, type=external)
    args = parser.parse_args()
    a, a_ex = load(args.first, args.inputs, args.gold)
    b, b_ex = load(args.second, args.inputs, args.gold)
    ids, items = blind(args.inputs)
    answers = dict(rows(args.gold, 2))
    if (set(a) != set(ids) or set(b) != set(ids) or set(answers) != set(ids)
            or any(a[i]['style'] != b[i]['style'] for i in ids)):
        raise ValueError('基线或题号不一致')
    exclude = a_ex | b_ex
    result = {'exclusions': len(exclude)}
    for group in [*LANGS, 'all']:
        lang = {i: r.lang for i, r in zip(ids, items) if i not in exclude
                and group in (r.lang, 'all')}
        y = np.array([LABELS.index(answers[i]) for i in lang])
        versions = {'style': [a[i]['style'] for i in lang],
                    'first': [a[i]['guarded'] for i in lang], 'second': [b[i]['guarded'] for i in lang]}
        summary = {k: summarize(y, v) for k, v in versions.items()}
        pred = {k: np.array([r[0] for r in v]) for k, v in versions.items()}
        for previous in ('style', 'first'):
            summary[previous + '_to_second'] = paired(y, np.array(list(lang.values())),
                                                      pred[previous], pred['second'])
        result[group] = {'n': len(lang), **summary}
    save(args.output, result)


if __name__ == '__main__':
    main()
