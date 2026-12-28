"""先封存所有模型与题面预测，再关联答案。新题首测与不同历史批次独立报告。"""
import argparse
from pathlib import Path
import time
import torch

from transfer_data import partitions, prepare
from transfer_model import classify, cpu_features, files, lock, read
from decision import LANGS, NAMES
from ms_encoder import digest, LABELS


def validate(ids, pairs):
    values = dict(pairs)
    if len(values) != len(pairs) or set(ids) != set(values):
        raise ValueError('重复、遗漏或多余的题号')
    return values


def overlaps(lib, ids, samples, previous):
    from corpus import legacy, rows
    data, dev, cal = partitions(lib)
    known = {lib.key(x.text) for x in [r for r, _ in data] + dev + cal}
    known.update(lib.key(text) for _, _, text in legacy.expand())
    earlier = {lib.key(t) for p in previous for _, _, t in rows(p, 3)}
    seen = set()
    result = {'used': [], 'previous': [], 'within': []}
    for i, row in zip(ids, samples, strict=True):
        k = lib.key(row.text)
        if k in known:
            result['used'].append(i)
        if k in earlier:
            result['previous'].append(i)
        if k in seen:
            result['within'].append(i)
        seen.add(k)
    return result


def predict(root, prior, snapshot, lib, configs):
    from corpus import blind
    from candidate import targets
    manifest = read(root / 'lock.json')
    if files(root, prior, snapshot) != manifest['identity']:
        raise ValueError('训练环境或模型已经发生变化')
    all_samples, runs = [], []
    for cfg in configs:
        folder = root / cfg['name']
        folder.mkdir()
        question = lib.external(cfg['inputs'])
        ids, samples = blind(question)
        previous = [lib.external(p) for p in cfg['previous']]
        proof = dict(inputs=digest(question), previous=[digest(p) for p in previous],
                     overlaps=overlaps(lib, ids, samples, previous), lock=digest(root / 'lock.json'))
        runs.append((folder, ids, proof))
        all_samples.extend(samples)
    # 推理按独立问句做掩码和池化，原型、中心、阈值都只取训练端结果。
    start = time.monotonic()
    x = cpu_features(root, prior, all_samples)
    results = classify(root, prior, x, targets(all_samples)[1], manifest['spec'])
    print('本地批量预测', len(all_samples), round(time.monotonic() - start, 2), flush=True)
    offset = 0
    for folder, ids, proof in runs:
        output = {k: {m: predictions[offset + pos] for m, predictions in results.items()}
                  for pos, k in enumerate(ids)}
        offset += len(ids)
        lib.save(folder / 'predictions.json', output)
        proof['predictions'] = digest(folder / 'predictions.json')
        lib.save(folder / 'sealed.json', proof)
        print(folder.name, len(ids), {k: len(v) for k, v in proof['overlaps'].items()}, flush=True)


def summarize(truth, predictions, ids, system, macro):
    from evaluate import summary
    pairs = [(truth[i], predictions[i][system]) for i in ids]
    out = summary(pairs, macro)
    old = [truth[i] == predictions[i]['original'][0] for i in ids]
    out['gain'] = sum(not ok and y == row[0] for ok, (y, row) in zip(old, pairs))
    out['loss'] = sum(ok and y != row[0] for ok, (y, row) in zip(old, pairs))
    out['high_wrong_accepted'] = sum(y != row[0] and row[1] >= .9 and row[3] for y, row in pairs)
    return out


def score(root, lib, configs):
    from corpus import blind, rows
    # 所有批次都完成预测和校验后才允许打开任一批次的答案。
    for cfg in configs:
        folder = root / cfg['name']
        proof = read(folder / 'sealed.json')
        if (proof['lock'] != digest(root / 'lock.json') or proof['inputs'] != digest(Path(cfg['inputs']))
                or proof['predictions'] != digest(folder / 'predictions.json')
                or proof['previous'] != [digest(Path(f)) for f in cfg['previous']]):
            raise ValueError('封存后文件变更')
    for cfg in configs:
        folder = root / cfg['name']
        ids, items = blind(cfg['inputs'])
        predictions = read(folder / 'predictions.json')
        if list(predictions) != ids:
            raise ValueError('预测与题号顺序不符')
        gold = lib.external(cfg['gold'])
        truth = {k: LABELS.index(v) for k, v in validate(ids, list(rows(gold, 2))).items()}
        groups = {'all': ids}
        for lang in LANGS:
            groups[lang] = [i for i, row in zip(ids, items) if row.lang == lang]
        report = {'gold': digest(gold), 'labels': LABELS}
        for kind in ('domains', 'facets'):
            if cfg.get(kind):
                path = lib.external(cfg[kind])
                report[kind] = digest(path)
                for k, g in validate(ids, list(rows(path, 2))).items():
                    groups.setdefault(kind + '/' + g, []).append(k)
        excluded = set(sum(read(folder / 'sealed.json')['overlaps'].values(), []))
        for run in ('full', 'fresh'):
            report[run] = {}
            for system in (*NAMES, 'combined', 'guarded'):
                result = {}
                for group, keys in groups.items():
                    kept = [i for i in keys if run == 'full' or i not in excluded]
                    if kept:
                        result[group] = summarize(truth, predictions, kept, system,
                                                  group in (*LANGS, 'all') or group.startswith('domains/'))
                report[run][system] = result
                print(folder.name, run, system,
                      [round(result[k]['macro_f1'], 4) for k in (*LANGS, 'all')],
                      result['all']['accepted'], result['all']['accepted_wrong'], result['all']['accepted_risk'])
        lib.save(folder / 'report.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['lock', 'predict', 'score'])
    parser.add_argument('root', type=Path)
    parser.add_argument('prior', type=Path)
    parser.add_argument('snapshot', type=Path)
    parser.add_argument('--batches', type=Path)
    parser.add_argument('--threads', type=int, default=5)
    args = parser.parse_args()
    torch.set_num_threads(args.threads)
    lib = prepare(args.snapshot)
    root = lib.external(args.root)
    if args.action == 'lock':
        lock(root, args.prior, args.snapshot, lib)
    else:
        configs = read(lib.external(args.batches))
        if not configs or len({c['name'] for c in configs}) != len(configs):
            raise ValueError('批次为空或重复')
        for c in configs:
            if not c['name'].isascii() or not c['name'].replace('-', '').isalnum():
                raise ValueError('无效批次名')
        if args.action == 'predict':
            predict(root, args.prior, args.snapshot, lib, configs)
        else:
            score(root, lib, configs)
