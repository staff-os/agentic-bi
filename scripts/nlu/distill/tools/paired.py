"""在两轮评分后重验封存，按批次汇总教师原答对题的回退及复核后仍被接纳的错误。"""
from collections import Counter
from pathlib import Path
import argparse
import json
import sys

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE / 'reliability'))
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE.parent / 'experiments'))
from risk import check
from audit import versions
from model import read, digest
from ms_encoder import LABELS
from corpus import blind, rows, external
from experiment import validate


def verify(root):
    identity = read(root / 'locked.json')['identity']
    for directory, role in [(root, 'experiment'), (HERE, 'sources')]:
        for name, expected in identity[role].items():
            if digest(directory / name) != expected:
                raise ValueError('实验材料与冻结版本不一致')
    settings = read(root / 'review/policy.json')
    if settings['versions'] != versions(root):
        raise ValueError('复核配置引用的材料已变化')
    return settings


def check_material(batch, directory):
    lines = (directory / 'SHA256SUMS').read_text(encoding='utf-8-sig').splitlines()
    expected = {name: value for value, name in (line.split('  ', 1) for line in lines)}
    if len(expected) != len(lines):
        raise ValueError('冻结清单文件名重复')
    for key in ('inputs', 'gold', 'domains', 'facets'):
        if key in batch:
            path = external(batch[key])
            if path.parent != directory or digest(path) != expected.get(path.name):
                raise ValueError('新盲题材料与冻结清单不符')


def paired(root):
    policy = verify(root)
    weights = read(root / 'review/lexical.json')
    grades = read(root / 'review/grades.json')
    result = {}
    for batch in [read(root / 'second.json'), *read(root / 'batches.json')]:
        name = batch['name']
        folder = root / ('review' if name == 'second' else name)
        proof = read(folder / 'sealed.json')
        inputs = external(batch['inputs'])
        if name in ('fresh', 'second'):
            check_material(batch, inputs.parent)
        if digest(inputs) != proof['inputs'] or digest(folder / 'predictions.json') != proof['predictions']:
            raise ValueError('预测或题面改变')
        if name == 'second':
            if proof['policy'] != digest(folder / 'policy.json'):
                raise ValueError('复核规则改变')
        elif (proof['lock'] != digest(root / 'locked.json')
              or proof['previous'] != [digest(external(p)) for p in batch['previous']]):
            raise ValueError('分类器或对照材料改变')
        ids, examples = blind(inputs)
        gold = validate(ids, list(rows(external(batch['gold']), 2)))
        predictions = read(folder / 'predictions.json')
        excluded = set(sum(proof['overlaps'].values(), []))
        loss, errors, passed_loss = Counter(), Counter(), Counter()
        total = Counter()
        for key, item in zip(ids, examples, strict=True):
            row = predictions[key]
            raw = row['distill12']
            _, keep = check(item.text, item.lang, raw, weights, policy)
            if (keep and not raw[3]) or ('review' in row and row['review'] != [*raw[:3], keep]):
                raise ValueError('复核改变了原始分数、标签或重新接纳拒判')
            if key in excluded:
                continue
            old, new, expected = LABELS[row['teacher'][0]], LABELS[raw[0]], gold[key]
            total.update(n=1, correct=int(new == expected), accepted=int(keep),
                         accepted_wrong=int(keep and new != expected))
            if expected != new:
                pair = expected + ' -> ' + new
                if old == expected:
                    loss[pair] += 1
                    if keep:
                        passed_loss[pair] += 1
                if keep:
                    errors[pair] += 1
        stats = grades[name]['fresh']['review']['all']
        if any(stats[k] != v for k, v in total.items()) or sum(loss.values()) != stats['vs_teacher']['loss']:
            raise ValueError('逐题核对与评分不符')
        result[name] = dict(total=total, loss=loss, accepted_loss=passed_loss, accepted_errors=errors)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=external)
    print(json.dumps(paired(parser.parse_args().root), indent=2))
