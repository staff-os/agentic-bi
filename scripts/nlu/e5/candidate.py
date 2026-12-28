"""阶段 2.2 的 E5 特征、核分类器与多视图裁决。输入中不使用用户或企业标识。"""
import json

from safetensors.torch import load_file, save_file
import torch
import torch.nn.functional as F

from materials import LABELS, LANGS, digest
from policy import VIEWS, accepted, calibrate, choose, combine, consensus, evaluate, rank, temperature
from fit_e5 import IntentEncoder

SOURCES = ('base', 'plain', 'paired')
OLD = ('contrast', 'style')


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def targets(items):
    return torch.tensor([r.label for r in items]), torch.tensor([LANGS.index(r.lang) for r in items])


def features(root):
    folder = root / 'models22'
    return {s: load_file(str(folder / (s + '-features.safetensors')))['features'] for s in SOURCES}


@torch.inference_mode()
def encode(root, base, texts):
    from transformers import AutoTokenizer
    model = IntentEncoder(base).eval()
    tokenizer = AutoTokenizer.from_pretrained(base, local_files_only=True)
    batch = tokenizer(['query: ' + t for t in texts], truncation=False, padding=True, return_tensors='pt')
    if batch.input_ids.shape[1] > 96:
        raise ValueError('存在超长输入，不允许截断')
    result = {}
    for variant in SOURCES:
        if variant != 'base':
            model.apply_delta(load_file(str(root / 'models22' / (variant + '.safetensors'))))
        rows = []
        for ids, mask in zip(batch.input_ids.split(32), batch.attention_mask.split(32), strict=True):
            width = int(mask.sum(1).max())
            logits, x = model(ids[:, :width], mask[:, :width])
            rows.append(torch.cat((x, logits), dim=1))
        result[variant] = torch.cat(rows)
    return result


def matrix(data, kind):
    hidden = [data[s][:, :384] for s in SOURCES]
    return torch.stack(hidden[:1] if kind == 'kernel' else hidden)


def kernel(x, z, weights, power):
    mu = x.mean(1, keepdim=True)
    a = F.normalize(x - mu, dim=-1)
    b = F.normalize(z - mu, dim=-1)
    cosine = sum(w * (bi @ ai.T) for ai, bi, w in zip(a, b, weights, strict=True))
    return ((1 + cosine) / 2).pow(power)


def fit_kernel(kind, features_all, n, y, dev_y, lang, folder):
    x = matrix(features_all, kind)
    train, dev = x[:, :n], x[:, n:]
    penalty = torch.bincount(y)[y].float()
    penalty /= penalty.mean()
    gold = F.one_hot(y, num_classes=len(LABELS)).float()
    mixtures = [(1.,)] if kind == 'kernel' else [(.5, .25, .25), (.75, .125, .125)]
    best = (-1, -1)
    for weights in mixtures:
        for power in (1, 3):
            gram = kernel(train, train, weights, power)
            tests = kernel(train, dev, weights, power)
            for reg in (.1, .3, 1.):
                system = gram.clone()
                system.diagonal().add_(reg * penalty)
                alpha = torch.cholesky_solve(gold, torch.linalg.cholesky(system))
                scores = evaluate(dev_y, lang, tests @ alpha)
                if rank(scores) > best:
                    best = rank(scores)
                    config = dict(weights=weights, power=power, reg=reg, dev=scores)
                    chosen = alpha
    save_file({'alpha': chosen.contiguous()}, str(folder / (kind + '.safetensors')))
    return config


def views(folder, train, data, spec):
    logits = {}
    heads = {}
    for k in ('kernel', 'joint'):
        item = spec[k]
        X, Z = matrix(train, k), matrix(data, k)
        alpha = load_file(str(folder / (k + '.safetensors')))['alpha']
        logits[k] = (kernel(X, Z, item['weights'], item['power']) @ alpha) * 10
    for k in ('plain', 'paired'):
        logits[k] = data[k][:, 384:392]
        heads[k] = data[k][:, 392:].softmax(1)
    return logits, heads


def predict_views(root, train, data, spec):
    raw, heads = views(root / 'heads', train, data, spec)
    probs = {k: (raw[k] / spec['temperature'][k]).softmax(1) for k in VIEWS}
    result = combine(probs, spec['fusion']['weights'])
    safe, votes = consensus(probs, heads, result)
    return probs, result, safe, votes


def fit(root, train_count, train_y, dev_items, calibration_items, calibration_features, data):
    if any(v.shape != (train_count + len(dev_items), 394) or not torch.isfinite(v).all()
           for v in data.values()):
        raise ValueError('编码缓存缺行或存在非有限值')
    dev_y, lang = targets(dev_items)
    heads = root / 'heads'
    heads.mkdir()
    prep = {k: fit_kernel(k, data, train_count, train_y, dev_y, lang, heads)
            for k in ('kernel', 'joint')}
    train = {k: v[:train_count] for k, v in data.items()}
    dev = {k: v[train_count:] for k, v in data.items()}
    raw, _ = views(heads, train, dev, prep)
    prep['temperature'] = {k: temperature(raw[k], dev_y) for k in VIEWS}
    probs = {k: (raw[k] / prep['temperature'][k]).softmax(1) for k in VIEWS}
    prep['fusion'] = choose(probs, dev_y, lang)
    prep['view_dev'] = {k: evaluate(dev_y, lang, probs[k]) for k in VIEWS}
    # 独立校准只选择接受边界，不根据它重新选择编码器或改变类别。
    cal_y, cal_lang = targets(calibration_items)
    prob, combined, safe, _ = predict_views(root, train, calibration_features, prep)
    all_rows = torch.ones_like(safe)
    prep['limits'] = {k: calibrate(s, cal_y, cal_lang, all_rows)
                      for k, s in {**prob, 'fusion': combined}.items()}
    prep['limits']['guarded'] = calibrate(combined, cal_y, cal_lang, safe)
    return prep


def baseline(folder, data, name, languages):
    # 沿用阶段 2.1 两个冻结特征核岭包、原温度及原阈值，禁止用新题重调。
    lock = read(folder / 'lock.json')
    item = read(folder / (name + '.json'))
    path = folder / (name + '.safetensors')
    if digest(path) != lock['sha256']['e5/' + path.name] or item['mix'] != 0:
        raise ValueError('基线版本或特征来源不符')
    params = load_file(str(path))
    settings = lock['models']['e5/' + name]
    scores = kernel(params['x'][:1], matrix(data, 'kernel'), [1.], item['power']) @ params['alpha']
    prob = (scores * 10 / settings['temperature']).softmax(1)
    keep = accepted(prob, languages, settings['limits'], torch.ones_like(languages, dtype=torch.bool))
    return prob, keep
